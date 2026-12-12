// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html
package app.kartei

import app.kartei.core.Backend
import app.kartei.core.BackendMethod
import app.kartei.core.Bridge
import app.kartei.core.ConfigMethods
import com.google.protobuf.ByteString
import com.google.protobuf.MessageLite
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A stand-in for Anki's backend: the native core is built for Android on arm64 only, so JVM tests talk to this.
 * Config keys live in a map; any other method answers with an empty message unless a test sets a handler.
 */
class FakeAnki : Bridge {
    class Call(val service: Int, val method: Int, val input: ByteArray, val thread: Thread)

    val config = ConcurrentHashMap<String, String>()
    val calls = CopyOnWriteArrayList<Call>()
    private val handlers = ConcurrentHashMap<Pair<Int, Int>, (ByteArray) -> MessageLite>()
    @Volatile var closed = 0

    fun on(m: BackendMethod, handler: (ByteArray) -> MessageLite) { handlers[m.service to m.method] = handler }
    fun fail(m: BackendMethod, why: String) = on(m) { throw IllegalStateException(why) }
    fun count(m: BackendMethod) = calls.count { it.service == m.service && it.method == m.method }
    fun callsOf(m: BackendMethod) = calls.filter { it.service == m.service && it.method == m.method }
    fun backend() = Backend(this)

    override fun command(service: Int, method: Int, input: ByteArray): ByteArray {
        calls += Call(service, method, input, Thread.currentThread())
        val payload = try {
            val handler = handlers[service to method]
            when {
                handler != null -> handler(input).toByteArray()
                service == ConfigMethods.getConfigJson.service && method == ConfigMethods.getConfigJson.method -> {
                    val key = anki.generic.String.parseFrom(input).`val`
                    val json = config[key] ?: throw IllegalStateException("not found: $key")
                    anki.generic.Json.newBuilder().setJson(ByteString.copyFromUtf8(json)).build().toByteArray()
                }
                service == ConfigMethods.setConfigJsonNoUndo.service && method == ConfigMethods.setConfigJsonNoUndo.method -> {
                    val r = anki.config.SetConfigJsonRequest.parseFrom(input)
                    config[r.key] = r.valueJson.toStringUtf8()
                    ByteArray(0)
                }
                else -> ByteArray(0)
            }
        } catch (e: Exception) {
            return byteArrayOf(0) + anki.backend.BackendError.newBuilder().setMessage(e.message ?: e.toString()).build().toByteArray()
        }
        return byteArrayOf(1) + payload
    }

    override fun close() { closed++ }
}

/** Wait (up to [ms]) until [done] holds; background work in DeckStore and ReviewSession runs on its own threads. */
fun eventually(ms: Long = 5000, done: () -> Boolean) {
    val until = System.currentTimeMillis() + ms
    while (!done()) {
        if (System.currentTimeMillis() > until) throw AssertionError("condition not met within $ms ms")
        Thread.sleep(10)
    }
    runCatching { org.robolectric.shadows.ShadowLooper.idleMainLooper() }
}
