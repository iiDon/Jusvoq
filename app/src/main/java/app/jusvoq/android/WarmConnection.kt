package app.jusvoq.android

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Only the host. The path, and anything that could identify the user, stays out. */
internal fun warmUrl(endpoint: String): HttpUrl? = endpoint.trim().toHttpUrlOrNull()
    ?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }
    ?.let { HttpUrl.Builder().scheme("https").host(it.host).port(it.port).build() }

/**
 * Opens the secure connection to the model provider before the first request needs it. Clients built from [http]
 * share its connections. No key, words or screen are sent, and a failure changes nothing.
 */
internal fun warmConnection(http: OkHttpClient, endpoint: String) {
    val call = http.newCall(Request.Builder().url(warmUrl(endpoint) ?: return).head().build())
    call.timeout().timeout(10, TimeUnit.SECONDS)
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = Unit
        override fun onResponse(call: Call, response: Response) = response.close()
    })
}
