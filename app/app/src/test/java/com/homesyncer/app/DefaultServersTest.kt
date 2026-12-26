package com.homesyncer.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DefaultServersTest {
    @Test
    fun pairsHomeAndRemoteDefaultServers() {
        val home = DefaultServers.home
        val remote = DefaultServers.remote!!
        assertNotNull(remote)
        assertNotEquals(home, remote)
        assertEquals(remote, DefaultServers.peer(home))
        assertEquals(home, DefaultServers.peer(remote))
        assertNull(DefaultServers.peer("http://192.168.10.50:8000"))
    }
}
