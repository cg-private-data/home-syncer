package com.homesyncer.app.sync

import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/** The local media stream failed while hashing/uploading; not a network problem. */
class MediaReadException(message: String, cause: Throwable? = null) : IOException(message, cause)

object ChunkPlanner {
    fun totalChunks(size: Long, chunkSize: Int): Int {
        require(chunkSize > 0) { "chunkSize must be positive" }
        if (size <= 0) return 0
        return ((size + chunkSize - 1) / chunkSize).toInt()
    }

    fun chunkLength(index: Int, size: Long, chunkSize: Int): Int {
        val offset = index.toLong() * chunkSize
        return minOf(chunkSize.toLong(), size - offset).coerceAtLeast(0).toInt()
    }

    fun missing(totalChunks: Int, received: Collection<Int>): List<Int> {
        val have = received.toSet()
        return (0 until totalChunks).filter { it !in have }
    }

    fun firstMissing(totalChunks: Int, received: Collection<Int>): Int =
        missing(totalChunks, received).firstOrNull() ?: totalChunks
}

/**
 * Streams a file from a single sequential InputStream and sends only chunks the
 * server has not acknowledged yet. Bytes belonging to already-received chunks
 * are consumed and skipped so later chunks can be resumed after a process kill.
 */
class ChunkedUploader(
    private val chunkSize: Int,
    private val size: Long
) {
    suspend fun upload(
        input: InputStream,
        received: Set<Int>,
        putChunk: suspend (index: Int, data: ByteArray) -> Unit,
        onChunkDone: suspend (index: Int) -> Unit = {}
    ) {
        require(chunkSize > 0) { "chunkSize must be positive" }
        val total = ChunkPlanner.totalChunks(size, chunkSize)
        if (total == 0) return
        val first = ChunkPlanner.firstMissing(total, received)
        if (first >= total) return

        skipFully(input, first.toLong() * chunkSize)
        for (index in first until total) {
            val length = ChunkPlanner.chunkLength(index, size, chunkSize)
            if (index in received) {
                skipFully(input, length.toLong())
            } else {
                val data = readFully(input, length)
                putChunk(index, data)
                onChunkDone(index)
            }
        }
    }

    private fun readFully(input: InputStream, length: Int): ByteArray {
        val data = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = try {
                input.read(data, offset, length - offset)
            } catch (e: IOException) {
                throw MediaReadException("failed to read chunk at $offset", e)
            }
            if (read < 0) {
                throw EOFException("stream ended after $offset of $length bytes")
            }
            offset += read
        }
        return data
    }

    private fun skipFully(input: InputStream, toSkip: Long) {
        var remaining = toSkip
        val scratch = ByteArray(64 * 1024)
        while (remaining > 0) {
            val want = minOf(remaining, scratch.size.toLong()).toInt()
            val read = try {
                input.read(scratch, 0, want)
            } catch (e: IOException) {
                throw MediaReadException("failed to skip $toSkip bytes", e)
            }
            if (read < 0) throw EOFException("stream ended while skipping $toSkip bytes")
            remaining -= read
        }
    }
}
