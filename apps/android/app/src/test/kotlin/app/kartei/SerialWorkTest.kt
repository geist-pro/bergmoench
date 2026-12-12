// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html
package app.kartei

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pace saves: one at a time, in the order they were made, and the last change is not lost when the screen goes away. */
@OptIn(ExperimentalCoroutinesApi::class)
class SerialWorkTest {
    @Test fun savesRunOneAfterAnotherInOrder() {
        val work = SerialWork(CoroutineScope(SupervisorJob() + Dispatchers.IO))
        val order = Collections.synchronizedList(mutableListOf<Int>())
        val running = AtomicInteger(); var most = 0
        val done = CountDownLatch(40)
        repeat(40) { i ->
            work.submit {
                most = maxOf(most, running.incrementAndGet())
                Thread.sleep((i % 3).toLong())
                order += i
                running.decrementAndGet()
                done.countDown()
            }
        }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals((0 until 40).toList(), order)
        assertEquals(1, most)
    }

    @Test fun aFailedSaveDoesNotStopTheNextOne() {
        val work = SerialWork(CoroutineScope(SupervisorJob() + Dispatchers.IO))
        val done = CountDownLatch(1)
        work.submit { throw IllegalStateException("disk full") }
        work.submit { done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
    }

    @Test fun flushSavesTheLastChangeAtOnce() = runTest {
        val saved = mutableListOf<Int>()
        val d = Debounced<Int>(this, 700) { saved += it }
        d.set(1); d.set(2)
        advanceTimeBy(300)
        d.flush()
        assertEquals(listOf(2), saved)
        advanceTimeBy(2000); runCurrent()
        assertEquals("flushed change saved twice", listOf(2), saved)
    }

    @Test fun aPauseSavesOnItsOwn() = runTest {
        val saved = mutableListOf<Int>()
        val d = Debounced<Int>(this, 700) { saved += it }
        d.set(5)
        advanceTimeBy(701); runCurrent()
        assertEquals(listOf(5), saved)
        d.flush()
        assertEquals("nothing pending, nothing to flush", listOf(5), saved)
    }
}
