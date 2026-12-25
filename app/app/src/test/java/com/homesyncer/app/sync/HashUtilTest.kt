package com.homesyncer.app.sync

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Test

class HashUtilTest {
    @Test
    fun hashesKnownSha256Vector() {
        val hash = HashUtil.sha256("abc".byteInputStream())
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            hash
        )
    }

    @Test
    fun hashesEmptyAndLargeStreams() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            HashUtil.sha256(ByteArrayInputStream(ByteArray(0)))
        )

        // 200,000 bytes of 0x01 exercises multiple read buffers (64 KiB each).
        val payload = ByteArray(200_000) { 1 }
        val hash = HashUtil.sha256(ByteArrayInputStream(payload))
        assertEquals(64, hash.length)
        // Deterministic and lowercase hex.
        assertEquals(hash, HashUtil.sha256(ByteArrayInputStream(payload)))
        assertEquals(hash.lowercase(), hash)
    }
}
