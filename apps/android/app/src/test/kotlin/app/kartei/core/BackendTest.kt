// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html
package app.kartei.core

import app.kartei.FakeAnki
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackendTest {
    @Test fun closeIsIdempotent() {
        val fake = FakeAnki()
        val b = fake.backend()
        b.close(); b.close()
        assertEquals(1, fake.closed)
    }

    @Test fun aCallAfterCloseFailsInsteadOfReachingNative() {
        val fake = FakeAnki()
        val b = fake.backend()
        b.close()
        val e = runCatching { b.run(CollectionMethods.getUndoStatus) }.exceptionOrNull()
        assertTrue(e is BackendFailure)
        assertEquals(0, fake.calls.size)
    }

    @Test fun closeWaitsForACallInFlight() {
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        val fake = FakeAnki()
        fake.on(CollectionMethods.getUndoStatus) { inside.countDown(); release.await(); anki.collection.UndoStatus.getDefaultInstance() }
        val b = fake.backend()
        val caller = Thread { b.run(CollectionMethods.getUndoStatus) }.apply { start() }
        assertTrue(inside.await(2, TimeUnit.SECONDS))
        val closer = Thread { b.close() }.apply { start() }
        Thread.sleep(100)
        assertEquals("closed while a call was still running", 0, fake.closed)
        release.countDown()
        caller.join(2000); closer.join(2000)
        assertFalse(closer.isAlive)
        assertEquals(1, fake.closed)
    }

    @Test fun aBackendErrorBecomesBackendFailure() {
        val fake = FakeAnki()
        fake.fail(CollectionMethods.undo, "nothing to undo")
        val e = runCatching { fake.backend().run(CollectionMethods.undo) }.exceptionOrNull()
        assertTrue(e is BackendFailure)
        assertEquals("nothing to undo", e!!.message)
    }
}
