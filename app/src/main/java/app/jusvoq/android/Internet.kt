package app.jusvoq.android

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

/**
 * Whether there is internet, without the permission to ask Android. A speech service without internet can say that it does not know the
 * language, and only this tells the two apart.
 */
internal object Internet {
    private const val TIMEOUT_MS = 3_000

    /** An address other phones or servers could answer to. A phone without any network has only its own. */
    fun attached(addresses: List<InetAddress>) = addresses.any { !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.isAnyLocalAddress }

    /**
     * Blocks for some seconds. [server]: the user's own model provider, which is only connected to. Nothing is sent. Null in a private
     * session, where the phone's addresses have to be enough.
     */
    fun there(server: okhttp3.HttpUrl?): Boolean {
        val own = runCatching { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { it.isUp }.flatMap { it.inetAddresses.toList() } }
        // When the phone does not say, the connection decides.
        if (own.isSuccess && !attached(own.getOrThrow())) return false
        if (server == null) return true
        return runCatching { Socket().use { it.connect(InetSocketAddress(InetAddress.getByName(server.host), server.port), TIMEOUT_MS) } }.isSuccess
    }
}
