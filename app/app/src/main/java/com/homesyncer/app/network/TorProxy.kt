package com.homesyncer.app.network

import com.homesyncer.app.tor.TorManager
import com.homesyncer.app.util.ServerUrl
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI

/** Routes only .onion hosts through the embedded Tor SOCKS port; everything else stays direct. */
object TorProxy {
    fun proxySelector(
        portProvider: () -> Int? = { TorManager.socksPortOrNull() }
    ): ProxySelector = object : ProxySelector() {
        override fun select(uri: URI): List<Proxy> {
            if (!ServerUrl.isOnionHost(uri.host)) return listOf(Proxy.NO_PROXY)
            val port = portProvider() ?: return listOf(Proxy.NO_PROXY)
            return listOf(
                Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))
            )
        }

        override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
    }
}
