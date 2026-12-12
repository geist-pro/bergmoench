// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html
package app.kartei.core

import com.google.protobuf.MessageLite
import com.google.protobuf.Parser
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

internal object Native {
    init { System.loadLibrary("kartei_core") }
    @JvmStatic external fun open(init: ByteArray): Long
    @JvmStatic external fun command(handle: Long, service: Int, method: Int, input: ByteArray): ByteArray
    @JvmStatic external fun close(handle: Long)
    @JvmStatic external fun version(): String
    @JvmStatic external fun capStates(states: ByteArray, daysLeft: Int): ByteArray
}

/** What Backend needs from the native core. Tests pass a stand-in, because the core is built for Android on arm64 only. */
internal interface Bridge {
    /** One status byte (1 ok, 0 encoded BackendError) followed by the payload. */
    fun command(service: Int, method: Int, input: ByteArray): ByteArray
    fun close()
}

private class NativeBridge(private val handle: Long) : Bridge {
    override fun command(service: Int, method: Int, input: ByteArray) = Native.command(handle, service, method, input)
    override fun close() = Native.close(handle)
}

class BackendFailure(message: String) : Exception(message)

/**
 * Anki's backend. Every call is one protobuf message in and one out. Calls block, so keep them off the main thread.
 * Calls may run in parallel (sync and its abort do); close waits for them, and a call after close fails here instead
 * of handing the native side a freed handle.
 */
class Backend internal constructor(private val bridge: Bridge) : AutoCloseable {
    constructor(languages: List<String> = listOf("en")) : this(openNative(languages))

    private val lock = ReentrantReadWriteLock()
    private var closed = false

    fun <T : MessageLite> call(method: BackendMethod, input: MessageLite, parser: Parser<T>): T {
        val framed = lock.read {
            if (closed) throw BackendFailure("The collection is closed.")
            bridge.command(method.service, method.method, input.toByteArray())
        }
        val payload = framed.copyOfRange(1, framed.size)
        if (framed[0].toInt() != 1) throw BackendFailure(anki.backend.BackendError.parseFrom(payload).message)
        return parser.parseFrom(payload)
    }

    fun run(method: BackendMethod, input: MessageLite = anki.generic.Empty.getDefaultInstance()) {
        call(method, input, anki.generic.Empty.parser())
    }

    override fun close() = lock.write {
        if (!closed) { closed = true; bridge.close() }
    }

    companion object {
        val ankiVersion: String get() = Native.version()

        private fun openNative(languages: List<String>): Bridge {
            val handle = Native.open(anki.backend.BackendInit.newBuilder().addAllPreferredLangs(languages).build().toByteArray())
            if (handle == 0L) throw BackendFailure("could not start the backend")
            return NativeBridge(handle)
        }
    }
}
