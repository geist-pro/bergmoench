// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html
package app.kartei

import app.kartei.core.CardsMethods
import app.kartei.core.CollectionMethods
import app.kartei.core.SchedulerMethods
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Undo follows Anki's own undo queue, one step per tap, and never ends the session. */
@RunWith(RobolectricTestRunner::class)
class ReviewUndoTest {
    private val fake = FakeAnki()
    /** Anki's undo queue as the fake keeps it: the last operation's name on top. */
    private val undoQueue = CopyOnWriteArrayList<String>()

    init {
        val card = anki.scheduler.QueuedCards.QueuedCard.newBuilder().setCard(anki.cards.Card.newBuilder().setId(7).setDeckId(1))
        fake.on(SchedulerMethods.getQueuedCards) { anki.scheduler.QueuedCards.newBuilder().addCards(card).setNewCount(3).build() }
        fake.on(SchedulerMethods.answerCard) { undoQueue += "Answer Card"; anki.collection.OpChanges.getDefaultInstance() }
        fake.on(CardsMethods.setFlag) { undoQueue += "Set Flag"; anki.collection.OpChangesWithCount.getDefaultInstance() }
        fake.on(SchedulerMethods.buryOrSuspendCards) { undoQueue += "Bury"; anki.collection.OpChangesWithCount.getDefaultInstance() }
        fake.on(CollectionMethods.undo) {
            if (undoQueue.isEmpty()) throw IllegalStateException("UndoEmpty")
            undoQueue.removeAt(undoQueue.size - 1)
            anki.collection.OpChangesAfterUndo.getDefaultInstance()
        }
        fake.on(CollectionMethods.getUndoStatus) { anki.collection.UndoStatus.newBuilder().setUndo(undoQueue.lastOrNull() ?: "").build() }
    }

    private fun session() = ReviewSession(fake.backend(), 1, "Deck").also { it.start(); settle(it); assertEquals(ReviewPhase.Question, it.phase) }
    private fun settle(s: ReviewSession) { s.awaitIdle(); eventually { true } }
    private fun answer(s: ReviewSession, rating: Rating = Rating.Good) {
        s.showAnswer(); assertEquals(ReviewPhase.Answer, s.phase)
        s.answer(rating); settle(s)
    }

    @Test fun undoTakesBackTheLastStepEvenWhenItWasAFlag() {
        val s = session()
        answer(s)
        assertEquals(1, s.answered); assertEquals(1, s.remembered)
        s.toggleFlag(1); settle(s)
        assertTrue(s.canUndo)
        s.undo(); settle(s)
        assertEquals("the flag went, the answer stays", listOf("Answer Card"), undoQueue)
        assertEquals(1, s.answered); assertEquals(1, s.remembered)
        assertTrue(s.canUndo)
        s.undo(); settle(s)
        assertEquals(0, s.answered); assertEquals(0, s.remembered)
        assertFalse(s.canUndo)
    }

    @Test fun aDoubleTapUndoesOnce() {
        val s = session()
        answer(s); answer(s, Rating.Forgot)
        s.undo(); s.undo(); settle(s)
        assertEquals(1, fake.count(CollectionMethods.undo))
        assertEquals(1, s.answered); assertEquals(1, s.remembered)
    }

    @Test fun undoAfterASyncClearedTheQueueKeepsTheSession() {
        val s = session()
        answer(s)
        undoQueue.clear() // a sync empties Anki's undo queue
        s.undo(); settle(s)
        assertFalse(s.phase is ReviewPhase.Failed)
        assertNotNull(s.message)
        assertFalse(s.canUndo)
        assertEquals(1, s.answered)
    }

    @Test fun aFailedUndoIsAMessageNotTheEnd() {
        val s = session()
        answer(s)
        fake.fail(CollectionMethods.undo, "database is locked")
        s.undo(); settle(s)
        assertFalse(s.phase is ReviewPhase.Failed)
        assertTrue(s.message!!.contains("database is locked"))
    }

    @Test fun undoingABuryLeavesTheCountsAlone() {
        val s = session()
        answer(s)
        s.putAway(suspend = false); settle(s)
        s.undo(); settle(s)
        assertEquals(1, s.answered)
        s.undo(); settle(s)
        assertEquals(0, s.answered)
    }

    @Test fun aFailedFlagIsTakenBackAndSaid() {
        val s = session()
        fake.fail(CardsMethods.setFlag, "database is locked")
        s.toggleFlag(2); settle(s)
        assertEquals(0, s.flag)
        assertNotNull(s.message)
    }

    @Test fun closingStopsTheWorkerAndLaterTapsAreIgnored() {
        val s = session()
        s.close()
        assertTrue(s.isClosed)
        s.showAnswer(); s.answer(Rating.Good); s.undo() // must not throw
    }
}
