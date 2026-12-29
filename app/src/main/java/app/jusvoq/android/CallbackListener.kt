package app.jusvoq.android

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Waits for one browser redirect on this phone. It listens on 127.0.0.1 only, so nothing on the network can reach it,
 * and answers one exact path. Another app on the phone can still connect: a request without the secret [state] is
 * turned away and the wait goes on, so it can neither finish nor cancel a sign-in.
 */
internal class CallbackListener(private val state: String, private val page: String) : Closeable {
    private val server = ServerSocket(0, MAX_OPEN, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
    private val open = ConcurrentHashMap.newKeySet<Socket>()
    private val host = "127.0.0.1:${server.localPort}"
    val redirect = "http://$host$PATH"

    /** The query of the accepted redirect. The listener is closed when this returns, fails or is cancelled. */
    suspend fun await(): Map<String, String> = withContext(Dispatchers.IO) {
        val answer = CompletableDeferred<Map<String, String>>()
        launch {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (_: IOException) { continue }
                // A browser may open idle spare connections, so one connection must not hold up the next.
                open += socket
                if (open.size > MAX_OPEN || server.isClosed) drop(socket)
                else launch {
                    try { serve(socket)?.let(answer::complete) } catch (_: IOException) { } finally { drop(socket) }
                }
            }
        }
        try { answer.await() } finally { close() }
    }

    private fun drop(socket: Socket) {
        open -= socket
        runCatching { socket.close() }
    }

    override fun close() {
        runCatching { server.close() }
        open.toList().forEach(::drop)
    }

    private fun serve(socket: Socket): Map<String, String>? {
        socket.soTimeout = 3_000
        val head = readHead(socket) ?: return null
        val query = accepted(head)
        val (status, body) = if (query != null) "200 OK" to page else "404 Not Found" to ""
        val bytes = body.toByteArray()
        socket.getOutputStream().run {
            write(("HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\n" +
                "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\n" +
                "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'\r\nConnection: close\r\n\r\n").toByteArray())
            write(bytes)
            flush()
        }
        return query
    }

    private fun readHead(socket: Socket): List<String>? {
        val input = socket.getInputStream().buffered()
        val text = StringBuilder()
        val until = System.nanoTime() + 10_000_000_000
        while (!text.endsWith("\r\n\r\n")) {
            val next = input.read()
            if (next < 0 || text.length >= MAX_HEAD || System.nanoTime() > until) return null
            text.append(next.toChar())
        }
        return text.split("\r\n")
    }

    private fun accepted(head: List<String>): Map<String, String>? {
        val request = head.first().split(' ')
        if (request.size != 3 || request[0] != "GET" || !request[2].startsWith("HTTP/1.")) return null
        val hosts = head.drop(1).filter { it.startsWith("host:", ignoreCase = true) }.map { it.substringAfter(':').trim() }
        if (hosts != listOf(host) || request[1].substringBefore('?') != PATH) return null
        val query = query(request[1].substringAfter('?', "")) ?: return null
        return query.takeIf { sameSecret(it["state"].orEmpty(), state) }
    }

    companion object {
        /** OpenAI lets only the port change between sign-ins, so this must stay the same in every version of the app. */
        const val PATH = "/auth/callback"
        private const val MAX_OPEN = 32
        private const val MAX_HEAD = 16_384

        /** Null when a name is repeated or badly encoded: two values for one name have no safe reading. */
        fun query(raw: String): Map<String, String>? {
            val values = HashMap<String, String>()
            for (pair in raw.split('&').filter(String::isNotEmpty)) {
                val name = runCatching { URLDecoder.decode(pair.substringBefore('='), "UTF-8") }.getOrNull() ?: return null
                val value = runCatching { URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8") }.getOrNull() ?: return null
                if (values.put(name, value) != null) return null
            }
            return values
        }
    }
}
