package com.phonelauncher.app.launch

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile

/**
 * Reads only newly appended lines from a growing log or JSONL file, resetting when the file disappears or shrinks.
 * Keeps incomplete trailing bytes across polls so a line or multi-byte UTF-8 sequence split across chunks or polls
 * is only decoded once its newline arrives, while optionally inspecting the current incomplete tail.
 */
internal class IncrementalLogReader(
    private val file: File,
    chunkSize: Int = DEFAULT_CHUNK_SIZE,
) {
    private var offset = 0L
    private val pending = ByteArrayOutputStream()
    private val buffer = ByteArray(chunkSize)
    internal var totalBytesRead = 0L
        private set

    fun read(
        onReset: () -> Unit = {},
        onPartialLine: ((String) -> Unit)? = null,
        onLine: (String) -> Unit,
    ) {
        if (!file.isFile) {
            if (offset != 0L || pending.size() > 0) {
                reset()
                onReset()
            }
            return
        }
        val length = file.length()
        if (length < offset) {
            reset()
            onReset()
        }
        var readAny = false
        if (length > offset) {
            RandomAccessFile(file, "r").use { raf ->
                val actualLength = raf.length()
                if (actualLength < offset) {
                    reset()
                    onReset()
                }
                raf.seek(offset)
                var remaining = actualLength - offset
                while (remaining > 0L) {
                    val toRead = minOf(remaining, buffer.size.toLong()).toInt()
                    val n = raf.read(buffer, 0, toRead)
                    if (n <= 0) break
                    readAny = true
                    offset += n
                    totalBytesRead += n
                    remaining -= n
                    processChunk(buffer, n, onLine)
                }
            }
        }
        if (readAny && onPartialLine != null && pending.size() > 0) {
            onPartialLine(decodePending())
        }
    }

    /** Advances past appended bytes without decoding them, while still detecting truncation or removal. */
    fun checkTruncationOrSkip(onReset: () -> Unit) {
        if (!file.isFile) {
            if (offset != 0L || pending.size() > 0) {
                reset()
                onReset()
            }
            return
        }
        val length = file.length()
        if (length < offset) {
            reset()
            onReset()
        } else if (length > offset) {
            offset = length
            pending.reset()
        }
    }

    fun reset() {
        offset = 0L
        pending.reset()
    }

    private fun processChunk(chunk: ByteArray, count: Int, onLine: (String) -> Unit) {
        var lineStart = 0
        for (i in 0 until count) {
            if (chunk[i] == NEWLINE) {
                val segLen = i - lineStart
                val line = if (pending.size() > 0) {
                    if (segLen > 0) pending.write(chunk, lineStart, segLen)
                    val decoded = decodePending()
                    pending.reset()
                    decoded
                } else {
                    decodeSlice(chunk, lineStart, segLen)
                }
                onLine(line)
                lineStart = i + 1
            }
        }
        val tailLen = count - lineStart
        if (tailLen > 0 && pending.size() < MAX_PENDING_BYTES) {
            val allowed = minOf(tailLen, MAX_PENDING_BYTES - pending.size())
            pending.write(chunk, lineStart, allowed)
        }
    }

    private fun decodePending(): String {
        val bytes = pending.toByteArray()
        return decodeSlice(bytes, 0, bytes.size)
    }

    private fun decodeSlice(bytes: ByteArray, start: Int, length: Int): String {
        val cleanLen = if (length > 0 && bytes[start + length - 1] == CR) length - 1 else length
        return if (cleanLen <= 0) "" else String(bytes, start, cleanLen, Charsets.UTF_8)
    }

    companion object {
        const val DEFAULT_CHUNK_SIZE = 64 * 1024
        private const val MAX_PENDING_BYTES = 1024 * 1024
        private const val NEWLINE = '\n'.code.toByte()
        private const val CR = '\r'.code.toByte()
    }
}
