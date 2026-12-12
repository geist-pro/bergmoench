// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html
package app.kartei

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Runs jobs one at a time, in the order they were handed in. Settings saves go through this: two saves launched
 * side by side could reach the collection in the wrong order and leave the older value behind.
 * A job that fails does not stop the ones after it; each job reports its own failure.
 */
class SerialWork(scope: CoroutineScope) {
    private val jobs = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init { scope.launch { for (job in jobs) runCatching { job() } } }

    fun submit(job: suspend () -> Unit) { jobs.trySend(job) }
}

/**
 * Waits [waitMs] after the last [set] before passing the value on, so a stepper held down saves once.
 * [flush] passes a waiting value on at once; call it when the screen goes away, or the last change is lost.
 * Use from one thread (the main thread in Compose).
 */
class Debounced<T>(private val scope: CoroutineScope, private val waitMs: Long, private val action: (T) -> Unit) {
    private var pending: Job? = null
    private var value: T? = null
    private var waiting = false

    fun set(v: T) {
        value = v; waiting = true
        pending?.cancel()
        pending = scope.launch { delay(waitMs); fire() }
    }

    fun flush() { pending?.cancel(); fire() }

    @Suppress("UNCHECKED_CAST")
    private fun fire() {
        if (!waiting) return
        waiting = false
        action(value as T)
    }
}
