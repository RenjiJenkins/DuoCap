package app.duocap.capture

import android.os.ParcelFileDescriptor
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Writes 16-bit mono PCM to a WAV file, fixing the header sizes on close. */
class WavWriter(pfd: ParcelFileDescriptor, private val sampleRate: Int) {
    private val channel = FileOutputStream(pfd.fileDescriptor).channel
    private val buffer = ByteBuffer.allocate(64 * 1024).order(ByteOrder.LITTLE_ENDIAN)
    private var dataBytes = 0L
    private var closed = false

    init {
        val h = header(0)
        while (h.hasRemaining()) channel.write(h)
    }

    fun write(samples: ShortArray, count: Int) {
        for (i in 0 until count) {
            if (buffer.remaining() < 2) flush()
            buffer.putShort(samples[i])
        }
    }

    fun writeSilence(frames: Int) {
        for (i in 0 until frames) {
            if (buffer.remaining() < 2) flush()
            buffer.putShort(0)
        }
    }

    private fun flush() {
        buffer.flip()
        while (buffer.hasRemaining()) dataBytes += channel.write(buffer)
        buffer.clear()
    }

    /** Finishes the file. The descriptor itself is closed by the OutputFile that owns it. */
    fun close() {
        if (closed) return
        closed = true
        flush()
        val h = header(dataBytes)
        var pos = 0L
        while (h.hasRemaining()) pos += channel.write(h, pos)
        try { channel.force(false) } catch (_: Exception) {}
    }

    private fun header(data: Long): ByteBuffer {
        val size = data.coerceAtMost(0xFFFFFFFFL - 36)
        return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt((36 + size).toInt())
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1) // PCM
            putShort(1) // mono
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray())
            putInt(size.toInt())
            flip()
        }
    }
}
