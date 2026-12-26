package com.homesyncer.app.network

import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TorProxyTest {
    @Test
    fun routesOnlyOnionHostsThroughLocalSocks() {
        val selector = TorProxy.proxySelector { 9150 }

        val onion = selector.select(URI("http://3m6ekqk.onion:8000")).single()
        assertEquals(Proxy.Type.SOCKS, onion.type())
        val address = onion.address() as InetSocketAddress
        assertEquals("127.0.0.1", address.hostString)
        assertEquals(9150, address.port)

        val upper = selector.select(URI("http://EXAMPLE.ONION:8000")).single()
        assertEquals(Proxy.Type.SOCKS, upper.type())

        assertEquals(
            Proxy.NO_PROXY,
            selector.select(URI("http://192.168.10.26:8000")).single()
        )
        assertEquals(
            Proxy.NO_PROXY,
            selector.select(URI("https://example.com/")).single()
        )
    }

    @Test
    fun fallsBackToDirectWhenTorPortIsUnavailable() {
        val selector = TorProxy.proxySelector { null }
        assertEquals(
            Proxy.NO_PROXY,
            selector.select(URI("http://3m6ekqk.onion:8000")).single()
        )
    }

    @Test
    fun onionClientUsesSocksAndLongerTimeoutsWhileDirectClientDoesNot() {
        val direct = HomeSyncerApi.directClient()
        val onion = HomeSyncerApi.onionClient { 9150 }

        val proxy = onion.proxySelector.select(URI("http://3m6ekqk.onion:8000")).single()
        assertEquals(Proxy.Type.SOCKS, proxy.type())
        assertEquals(9150, (proxy.address() as InetSocketAddress).port)
        assertTrue(onion.readTimeoutMillis > direct.readTimeoutMillis)
        assertTrue(onion.writeTimeoutMillis > direct.writeTimeoutMillis)

        assertEquals(
            Proxy.NO_PROXY,
            direct.proxySelector.select(URI("http://3m6ekqk.onion:8000")).single()
        )

        val onionDefault = HomeSyncerApi.defaultClient("http://3m6ekqk.onion:8000")
        val lanDefault = HomeSyncerApi.defaultClient("http://192.168.10.26:8000")
        assertTrue(onionDefault.readTimeoutMillis > lanDefault.readTimeoutMillis)
    }
}
