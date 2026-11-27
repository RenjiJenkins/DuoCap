package app.duocap.capture

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log
import kotlin.math.min

/** AAC encoder for the game audio track inside screen.mp4. Used from a single thread. */
class AacEncoder(
    private val muxer: SyncedMuxer,
    private val sampleRate: Int,
    private val channels: Int,
    bitrate: Int,
) {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    private val info = MediaCodec.BufferInfo()
    private val frameBytes = 2 * channels
    private var track = -1
    private var lastOutPts = -1L
    private var lastInPts = 0L

    @Volatile
    var firstWrittenUs = -1L
        private set

    init {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    }

    fun start() {
        codec.start()
        // Feed a little silence stamped before T0 so the encoder reports its format right away
        // (the muxer waits for every track's format). Output with a negative time is discarded.
        encode(ByteArray(1024 * frameBytes), 0, 1024 * frameBytes, -500_000L)
    }

    /** Queues 16-bit PCM. [ptsUs] is relative to T0. */
    fun encode(data: ByteArray, offset: Int, length: Int, ptsUs: Long) {
        var pos = offset
        val end = offset + length
        var pts = ptsUs
        var attempts = 0
        while (pos < end) {
            val idx = codec.dequeueInputBuffer(10_000)
            if (idx < 0) {
                drain(false)
                if (++attempts > 50) return // encoder stuck: drop this chunk rather than block capture
                continue
            }
            val input = codec.getInputBuffer(idx) ?: return
            input.clear()
            var n = min(input.remaining(), end - pos)
            n -= n % frameBytes
            if (n <= 0) {
                codec.queueInputBuffer(idx, 0, 0, pts, 0)
                return
            }
            input.put(data, pos, n)
            codec.queueInputBuffer(idx, 0, n, pts, 0)
            lastInPts = pts
            pos += n
            pts += (n / frameBytes) * 1_000_000L / sampleRate
            drain(false)
        }
    }

    private fun drain(untilEos: Boolean) {
        var idle = 0
        while (true) {
            val idx = codec.dequeueOutputBuffer(info, if (untilEos) 10_000 else 0)
            when {
                idx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!untilEos || ++idle > 100) return
                }
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (track < 0) track = muxer.addTrack(codec.outputFormat)
                }
                idx >= 0 -> {
                    val buf = codec.getOutputBuffer(idx)
                    val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    if (buf != null && info.size > 0 && !isConfig && track >= 0 && info.presentationTimeUs >= 0) {
                        val pts = if (info.presentationTimeUs <= lastOutPts) lastOutPts + 1 else info.presentationTimeUs
                        lastOutPts = pts
                        if (firstWrittenUs < 0) firstWrittenUs = pts
                        val out = MediaCodec.BufferInfo().apply { set(info.offset, info.size, pts, info.flags) }
                        muxer.write(track, buf, out)
                    }
                    codec.releaseOutputBuffer(idx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                }
            }
        }
    }

    fun finish() {
        try {
            val idx = codec.dequeueInputBuffer(100_000)
            if (idx >= 0) {
                codec.queueInputBuffer(idx, 0, 0, lastInPts + 1, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                drain(true)
            }
        } catch (e: Exception) {
            Log.w(TAG, "finish failed", e)
        }
        release()
    }

    fun release() {
        try { codec.stop() } catch (_: Exception) {}
        try { codec.release() } catch (_: Exception) {}
    }

    companion object {
        private const val TAG = "AacEncoder"
    }
}
