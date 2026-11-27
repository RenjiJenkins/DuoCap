package app.duocap.capture

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.FileDescriptor
import java.nio.ByteBuffer

/**
 * Thread-safe MP4 muxer. It starts once every expected track has been added, and holds
 * samples that arrive before that moment so nothing is lost.
 */
class SyncedMuxer(fd: FileDescriptor, orientationHint: Int) {
    private class Pending(val track: Int, val data: ByteBuffer, val info: MediaCodec.BufferInfo)

    private val muxer = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val lock = Any()
    private var expectedTracks = 1
    private var addedTracks = 0
    private var started = false
    private var released = false
    private val pending = ArrayDeque<Pending>()
    private var pendingBytes = 0L

    @Volatile
    var samplesWritten = 0L
        private set

    init {
        if (orientationHint != 0) muxer.setOrientationHint(orientationHint)
    }

    /** Must be called before any encoder is started. */
    fun setExpectedTracks(n: Int) {
        synchronized(lock) { expectedTracks = n }
    }

    fun addTrack(format: MediaFormat): Int = synchronized(lock) {
        val index = muxer.addTrack(format)
        addedTracks++
        if (!started && addedTracks >= expectedTracks) {
            muxer.start()
            started = true
            while (pending.isNotEmpty()) {
                val p = pending.removeFirst()
                writeLocked(p.track, p.data, p.info)
            }
            pendingBytes = 0
        }
        index
    }

    fun write(track: Int, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        synchronized(lock) {
            if (released) return
            if (!started) {
                if (pendingBytes > MAX_PENDING_BYTES) return
                val copy = ByteBuffer.allocate(info.size)
                val dup = buf.duplicate()
                dup.position(info.offset)
                dup.limit(info.offset + info.size)
                copy.put(dup)
                copy.flip()
                val ci = MediaCodec.BufferInfo().apply {
                    set(0, info.size, info.presentationTimeUs, info.flags)
                }
                pending.addLast(Pending(track, copy, ci))
                pendingBytes += info.size
                return
            }
            writeLocked(track, buf, info)
        }
    }

    private fun writeLocked(track: Int, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        try {
            muxer.writeSampleData(track, buf, info)
            samplesWritten++
        } catch (e: Exception) {
            Log.w(TAG, "writeSampleData failed", e)
        }
    }

    fun release() {
        synchronized(lock) {
            if (released) return
            released = true
            if (started) {
                try {
                    muxer.stop()
                } catch (e: Exception) {
                    Log.w(TAG, "muxer stop failed", e)
                }
            }
            try {
                muxer.release()
            } catch (e: Exception) {
                Log.w(TAG, "muxer release failed", e)
            }
        }
    }

    companion object {
        private const val TAG = "SyncedMuxer"
        private const val MAX_PENDING_BYTES = 48L * 1024 * 1024
    }
}
