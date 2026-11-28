package app.frict.android

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

/** Accepts every connection and never answers; [close] drops them all. */
class HungServer : AutoCloseable {
    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val accepted = CopyOnWriteArrayList<Socket>()

    val url = "http://127.0.0.1:${server.localPort}"

    init {
        Thread {
            while (!server.isClosed) {
                try {
                    accepted += server.accept()
                } catch (_: Exception) {
                    return@Thread
                }
            }
        }.apply { isDaemon = true }.start()
    }

    fun connections() = accepted.size

    override fun close() {
        server.close()
        accepted.forEach(Socket::close)
    }
}
