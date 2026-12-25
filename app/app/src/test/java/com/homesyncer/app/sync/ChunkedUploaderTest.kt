package com.homesyncer.app.sync

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ChunkedUploaderTest {
    private fun payload(size: Int): ByteArray = ByteArray(size) { (it % 251).toByte() }

    @Test
    fun plansAndFindsMissingChunks() {
        assertEquals(0, ChunkPlanner.totalChunks(0, 10))
        assertEquals(1, ChunkPlanner.totalChunks(1, 10))
        assertEquals(3, ChunkPlanner.totalChunks(25, 10))
        assertEquals(10, ChunkPlanner.chunkLength(0, 25, 10))
        assertEquals(10, ChunkPlanner.chunkLength(1, 25, 10))
        assertEquals(5, ChunkPlanner.chunkLength(2, 25, 10))
        assertEquals(0, ChunkPlanner.chunkLength(3, 25, 10))
        assertEquals(listOf(0, 2), ChunkPlanner.missing(4, listOf(1, 3)))
        assertEquals(0, ChunkPlanner.firstMissing(4, listOf(1, 2, 3)))
        assertEquals(4, ChunkPlanner.firstMissing(4, listOf(0, 1, 2, 3)))
    }

    @Test
    fun uploadsEveryChunkInOrder() = runBlocking {
        val data = payload(25)
        val sent = mutableListOf<Pair<Int, ByteArray>>()
        val progress = mutableListOf<Int>()
        ChunkedUploader(chunkSize = 10, size = 25).upload(
            input = ByteArrayInputStream(data),
            received = emptySet(),
            putChunk = { index, bytes -> sent.add(index to bytes) },
            onChunkDone = { progress.add(it) }
        )

        assertEquals(listOf(0, 1, 2), sent.map { it.first })
        assertArrayEquals(data.copyOfRange(0, 10), sent[0].second)
        assertArrayEquals(data.copyOfRange(10, 20), sent[1].second)
        assertArrayEquals(data.copyOfRange(20, 25), sent[2].second)
        assertEquals(listOf(0, 1, 2), progress)
    }

    @Test
    fun resumesBySkippingAlreadyReceivedChunks() = runBlocking {
        val data = payload(45)
        val sent = mutableListOf<Pair<Int, ByteArray>>()
        // Total chunks = 5 (10,10,10,10,5). Server already has 0, 2, 3.
        ChunkedUploader(chunkSize = 10, size = 45).upload(
            input = ByteArrayInputStream(data),
            received = setOf(0, 2, 3),
            putChunk = { index, bytes -> sent.add(index to bytes) }
        )

        assertEquals(listOf(1, 4), sent.map { it.first })
        assertArrayEquals(data.copyOfRange(10, 20), sent[0].second)
        assertArrayEquals(data.copyOfRange(40, 45), sent[1].second)
    }

    @Test
    fun uploadsNothingWhenServerHasAllChunks() = runBlocking {
        val sent = mutableListOf<Int>()
        ChunkedUploader(chunkSize = 10, size = 20).upload(
            input = ByteArrayInputStream(payload(20)),
            received = setOf(0, 1),
            putChunk = { index, _ -> sent.add(index) }
        )
        assertTrue(sent.isEmpty())
    }

    @Test
    fun wrapsLocalStreamFailuresAsMediaReadException() = runBlocking {
        val failing = object : InputStream() {
            override fun read(): Int = throw IOException("disk went away")
        }
        try {
            ChunkedUploader(chunkSize = 10, size = 5).upload(
                input = failing,
                received = emptySet(),
                putChunk = { _, _ -> }
            )
            fail("expected MediaReadException")
        } catch (e: MediaReadException) {
            assertTrue(e.message.orEmpty().contains("failed to read"))
        }
    }
}
