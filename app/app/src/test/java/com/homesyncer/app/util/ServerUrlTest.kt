package com.homesyncer.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerUrlTest {
    @Test
    fun normalizesHostPortAndSchemes() {
        assertEquals("http://100.118.72.9:8000", ServerUrl.normalize("100.118.72.9:8000"))
        assertEquals(
            "http://100.118.72.9:8000",
            ServerUrl.normalize("  http://100.118.72.9:8000/  ")
        )
        assertEquals(
            "https://phone.tailnet.ts.net",
            ServerUrl.normalize("https://phone.tailnet.ts.net/")
        )
    }

    @Test
    fun rejectsInvalidOrTrickyInputs() {
        assertNull(ServerUrl.normalize(""))
        assertNull(ServerUrl.normalize("   "))
        assertNull(ServerUrl.normalize("ftp://host"))
        assertNull(ServerUrl.normalize("http://user:pass@host"))
        assertNull(ServerUrl.normalize("http://host/path?query=1"))
        assertNull(ServerUrl.normalize("http://host/#frag"))
    }

    @Test
    fun hostStripsSchemeAndPath() {
        assertEquals("100.118.72.9:8000", ServerUrl.host("http://100.118.72.9:8000/"))
        assertEquals("home-pc.tailnet.ts.net", ServerUrl.host("home-pc.tailnet.ts.net"))
        assertEquals("100.118.72.9:8000", ServerUrl.host("100.118.72.9:8000"))
    }

    @Test
    fun detectsOnionHostsCaseInsensitivelyWithOrWithoutPort() {
        assertTrue(ServerUrl.isOnion("http://3m6ekqk.onion:8000"))
        assertTrue(ServerUrl.isOnion("3m6ekqk.onion:8000"))
        assertTrue(ServerUrl.isOnion("http://EXAMPLE.ONION/"))
        assertFalse(ServerUrl.isOnion("http://192.168.10.26:8000"))
        assertFalse(ServerUrl.isOnion("http://onion.example.com"))
        assertFalse(ServerUrl.isOnion("http://notonion:8000"))
        assertFalse(ServerUrl.isOnion("not a url"))
    }

    @Test
    fun displayNameUsesHomePcForDefaultServerOnly() {
        val defaultUrl = "http://100.118.72.9:8000"
        assertEquals("Home PC", ServerUrl.displayName(defaultUrl, defaultUrl))
        assertEquals("Home PC", ServerUrl.displayName("100.118.72.9:8000", defaultUrl))
        assertEquals(
            "other.ts.net:8000",
            ServerUrl.displayName("http://other.ts.net:8000/", defaultUrl)
        )
    }
}
