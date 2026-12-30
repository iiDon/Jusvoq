package app.jusvoq.android

import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * OpenAI's sign-in, key, model and Responses endpoints on a real local socket. Every value is synthetic.
 * [client] sends the app's real requests here and records the address each one was meant for.
 */
internal class FakeOpenAi : AutoCloseable {
    class Seen(val url: String, val authorization: String?, val body: String) {
        val form get() = CallbackListener.query(body)!!
        val json get() = JSONObject(body)
    }

    class Answer(val status: Int, val body: String)

    /** The server's side of one WebSocket. [next] is null once the app closed it. */
    class Peer(val authorization: String?, val url: String, private val input: java.io.InputStream, private val out: OutputStream) {
        /** Size of the last message. */
        var bytes = 0
            private set
        @Volatile var closed = false
            private set

        fun next(): JSONObject? {
            val text = java.io.ByteArrayOutputStream()
            while (true) {
                val first = input.read()
                if (first < 0) { closed = true; return null }
                val second = input.read()
                check(second and 0x80 != 0) { "A client masks its frames" }
                val length = when (val n = second and 0x7f) { 126 -> number(2); 127 -> number(8); else -> n }
                val mask = input.readNBytes(4)
                val data = input.readNBytes(length)
                for (i in data.indices) data[i] = (data[i].toInt() xor mask[i % 4].toInt()).toByte()
                when (first and 0x0f) {
                    8 -> { closed = true; runCatching { frame(8, data) }; return null }
                    9 -> frame(10, data)
                    0, 1 -> {
                        text.write(data)
                        if (first and 0x80 != 0) { bytes = text.size(); return JSONObject(text.toString("UTF-8")) }
                    }
                }
            }
        }

        private fun number(bytes: Int) = input.readNBytes(bytes).fold(0) { sum, b -> (sum shl 8) or (b.toInt() and 0xff) }

        fun send(vararg events: JSONObject) = events.forEach { frame(1, it.toString().toByteArray()) }

        @Synchronized private fun frame(kind: Int, data: ByteArray) {
            out.write(0x80 or kind)
            if (data.size < 126) out.write(data.size)
            else { out.write(127); for (i in 7 downTo 0) out.write(((data.size.toLong() shr (8 * i)) and 0xff).toInt()) }
            out.write(data)
            out.flush()
        }
    }

    /** What the server answers instead of opening a WebSocket. */
    @Volatile var refusal: Answer? = null
    val peers = CopyOnWriteArrayList<Peer>()
    /** Every attempt to open one. */
    val upgrades = CopyOnWriteArrayList<Seen>()
    /** Talks to one open WebSocket. When it returns the connection ends. */
    @Volatile var socket: (Peer) -> Unit = { while (it.next() != null) Unit }

    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val seen = CopyOnWriteArrayList<Seen>()
    fun to(url: String) = seen.filter { it.url == url }

    var token: (Map<String, String>) -> Answer = { Answer(500, "") }
    var revoke: () -> Answer = { Answer(200, "") }
    var models: (String?) -> Answer = { Answer(200, """{"models":[]}""") }
    var jwks: () -> Answer = { Answer(200, keys(KEY_ID, signing.first)) }
    /** Writes the raw reply itself, so a test can pause or cut the stream anywhere. */
    var responses: (Seen, OutputStream) -> Unit = { _, out -> sse(out) }

    val client: OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        check(request.url.isHttps && request.url.host in setOf("auth.openai.com", "api.openai.com")) { "Left OpenAI" }
        chain.proceed(request.newBuilder().url("http://127.0.0.1:${server.localPort}${request.url.encodedPath}")
            .header("X-Meant-For", request.url.toString()).build())
    }.build()

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: continue
                thread(isDaemon = true) { runCatching { socket.use(::serve) } }
            }
        }
    }

    private fun serve(socket: Socket) {
        val input = socket.getInputStream()
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) head.append(input.read().also { if (it < 0) return }.toChar())
        val headers = head.lines().drop(1).filter { ':' in it }.associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        val body = String(input.readNBytes(headers["content-length"]?.toInt() ?: 0))
        val request = Seen(headers.getValue("x-meant-for"), headers["authorization"], body)
        if (headers["upgrade"] == "websocket") {
            upgrades += request
            refusal?.let { return reply(socket.getOutputStream(), it) }
            val accept = Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-1")
                .digest((headers.getValue("sec-websocket-key") + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
            socket.getOutputStream().run {
                write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n".toByteArray())
                flush()
            }
            return this.socket(Peer(request.authorization, request.url, input, socket.getOutputStream()).also(peers::add))
        }
        seen += request
        val out = socket.getOutputStream()
        when (request.url) {
            OpenAiAuth.TOKEN -> reply(out, token(request.form))
            OpenAiAuth.REVOKE -> reply(out, revoke())
            OpenAiAuth.JWKS -> reply(out, jwks())
            OpenAiAuth.MODELS -> reply(out, models(request.authorization))
            OpenAiAuth.RESPONSES -> responses(request, out)
            else -> reply(out, Answer(404, ""))
        }
    }

    override fun close() = server.close()

    companion object {
        const val KEY_ID = "fixture-key"

        fun pair(bits: Int = 2048): Pair<RSAPublicKey, PrivateKey> = KeyPairGenerator.getInstance("RSA").run {
            initialize(bits)
            generateKeyPair().let { it.public as RSAPublicKey to it.private }
        }

        val signing by lazy { pair() }

        fun b64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

        fun keys(id: String, key: RSAPublicKey) = JSONObject().put("keys", JSONArray().put(JSONObject()
            .put("kty", "RSA").put("alg", "RS256").put("use", "sig").put("kid", id)
            .put("n", b64(key.modulus.toByteArray())).put("e", b64(key.publicExponent.toByteArray())))).toString()

        fun claims(client: String, nonce: String, subject: String = "user-1", now: Long = System.currentTimeMillis() / 1000) = JSONObject()
            .put("iss", OpenAiAuth.ISSUER).put("aud", client).put("sub", subject).put("email", "person@example.com")
            .put("exp", now + 600).put("nonce", nonce)

        fun jwt(claims: JSONObject, key: PrivateKey = signing.second, header: String = """{"alg":"RS256","kid":"$KEY_ID"}"""): String {
            val text = b64(header.toByteArray()) + "." + b64(claims.toString().toByteArray())
            return text + "." + b64(Signature.getInstance("SHA256withRSA").run { initSign(key); update(text.toByteArray()); sign() })
        }

        fun tokens(n: Int, idToken: String? = null, scope: String = OpenAiAuth.SCOPES) = Answer(200, JSONObject()
            .put("access_token", "SECRET_ACCESS_$n").put("refresh_token", "SECRET_REFRESH_$n").put("token_type", "Bearer")
            .put("expires_in", 3600).put("scope", scope).apply { idToken?.let { put("id_token", it) } }.toString())

        fun reply(out: OutputStream, answer: Answer) {
            val bytes = answer.body.toByteArray()
            out.write("HTTP/1.1 ${answer.status} X\r\nContent-Length: ${bytes.size}\r\nx-request-id: req_1\r\nLocation: https://other.invalid/\r\nConnection: close\r\n\r\n".toByteArray())
            out.write(bytes)
            out.flush()
        }

        fun sse(out: OutputStream, vararg events: JSONObject) {
            out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n".toByteArray())
            events.forEach { event(out, it) }
        }

        fun event(out: OutputStream, event: JSONObject) {
            out.write("event: ${event.getString("type")}\ndata: $event\n\n".toByteArray())
            out.flush()
        }

        // ---- events, as developers.openai.com/api/reference/resources/responses/streaming-events shows them ----

        fun added(index: Int, type: String) = JSONObject().put("type", "response.output_item.added").put("output_index", index)
            .put("item", JSONObject().put("type", type).put("status", "in_progress"))
        fun delta(index: Int, text: String) = JSONObject().put("type", "response.output_text.delta").put("output_index", index)
            .put("content_index", 0).put("delta", text)
        fun done(index: Int, item: JSONObject) = JSONObject().put("type", "response.output_item.done").put("output_index", index).put("item", item)
        fun message(text: String, phase: String? = null) = JSONObject().put("id", "msg_1").put("type", "message").put("role", "assistant")
            .put("status", "completed").put("content", JSONArray().put(JSONObject().put("type", "output_text").put("text", text)
                .put("annotations", JSONArray()))).apply { phase?.let { put("phase", it) } }
        fun call(id: String, name: String, args: String) = JSONObject().put("id", "fc_$id").put("type", "function_call").put("status", "completed")
            .put("call_id", id).put("namespace", "phone").put("name", name).put("arguments", args)
        fun reasoning() = JSONObject().put("id", "rs_1").put("type", "reasoning").put("summary", JSONArray()).put("encrypted_content", "OPAQUE")
        /** A whole valid stream that can be continued from [id]. */
        fun stream(id: String, vararg items: JSONObject): List<JSONObject> =
            listOf(JSONObject().put("type", "response.created").put("response", JSONObject().put("id", id))) +
                stream(*items).onEach { if (it.getString("type") == "response.completed") it.getJSONObject("response").put("id", id) }

        /** A refusal in the form of the WebSocket guide. */
        fun refused(status: Int, code: String, param: String? = null) = JSONObject().put("type", "error").put("status", status)
            .put("error", JSONObject().put("type", "invalid_request_error").put("code", code).put("message", "words").put("param", param ?: JSONObject.NULL))

        fun completed(vararg output: JSONObject) = JSONObject().put("type", "response.completed").put("response", JSONObject()
            .put("status", "completed").put("error", JSONObject.NULL).put("incomplete_details", JSONObject.NULL).put("output", JSONArray(output.toList())))

        /** A whole valid stream for [items]. */
        fun stream(vararg items: JSONObject): List<JSONObject> = items.flatMapIndexed { i, item ->
            listOf(added(i, item.getString("type"))) + (if (item.getString("type") == "message")
                ResponsesApi.messageText(item).chunked(5).map { delta(i, it) } else emptyList()) + done(i, item)
        } + completed(*items)
    }
}
