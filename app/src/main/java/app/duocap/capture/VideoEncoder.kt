package app.duocap.capture

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * H.264 encoder fed through an input Surface (screen or camera). Frames before the session's
 * T0 are dropped; writing begins at the first key frame after T0 and timestamps are made
 * relative to T0 so every file shares one timeline.
 */
class VideoEncoder(
    private val tag: String,
    width: Int,
    height: Int,
    fps: Int,
    bitrate: Int,
    private val clock: SessionClock,
    private val muxer: SyncedMuxer,
    repeatFrames: Boolean,
) {
    private val thread = HandlerThread("enc-$tag").apply { start() }
    private val codec: MediaCodec = VideoSizes.encoderName
        ?.let { runCatching { MediaCodec.createByCodecName(it) }.getOrNull() }
        ?: MediaCodec.createEncoderByType(VideoSizes.MIME)

    private var track = -1
    private var ptsOffsetUs: Long? = null
    private var writing = false
    private var lastPtsUs = -1L
    private val eos = CountDownLatch(1)

    /** Microseconds after T0 of the first frame written, or -1 if none. */
    @Volatile
    var firstWrittenUs = -1L
        private set

    @Volatile
    var framesWritten = 0L
        private set

    private val callback = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = Unit

        override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            try {
                val buf = codec.getOutputBuffer(index)
                val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                if (buf != null && info.size > 0 && !isConfig) handleSample(buf, info)
                codec.releaseOutputBuffer(index, false)
            } catch (e: Exception) {
                Log.w(TAG, "$tag output failed", e)
            }
            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) eos.countDown()
        }

        override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
            Log.e(TAG, "$tag codec error", e)
            eos.countDown()
        }

        override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
            if (track < 0) track = muxer.addTrack(format)
        }
    }

    val inputSurface: Surface

    init {
        codec.setCallback(callback, Handler(thread.looper))
        try {
            codec.configure(format(width, height, fps, bitrate, repeatFrames, extras = true), null, null,
                MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (e: Exception) {
            // Some encoders reject optional keys; retry with the basics only.
            Log.w(TAG, "$tag configure with extras failed, retrying", e)
            codec.reset()
            codec.setCallback(callback, Handler(thread.looper))
            codec.configure(format(width, height, fps, bitrate, repeatFrames, extras = false), null, null,
                MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
        inputSurface = codec.createInputSurface()
    }

    private fun format(w: Int, h: Int, fps: Int, bitrate: Int, repeat: Boolean, extras: Boolean) =
        MediaFormat.createVideoFormat(VideoSizes.MIME, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            if (repeat) {
                // The screen only sends frames when something changes; repeat the last one so the
                // video keeps a steady frame rate (video editors prefer that).
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L / fps)
                if (extras) setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, fps.toFloat())
            }
        }

    fun start() = codec.start()

    fun requestKeyFrame() {
        try {
            codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        } catch (e: Exception) {
            Log.w(TAG, "$tag key frame request failed", e)
        }
    }

    private fun handleSample(buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        val t0 = clock.t0Ns
        if (t0 < 0 || track < 0) return
        val offset = ptsOffsetUs ?: detectOffset(info.presentationTimeUs).also { ptsOffsetUs = it }
        val relUs = info.presentationTimeUs - offset - t0 / 1000
        if (relUs < 0) return
        if (!writing) {
            if ((info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) == 0) return
            writing = true
            firstWrittenUs = relUs
        }
        val pts = if (relUs <= lastPtsUs) lastPtsUs + 1 else relUs
        lastPtsUs = pts
        val out = MediaCodec.BufferInfo().apply { set(info.offset, info.size, pts, info.flags) }
        muxer.write(track, buf, out)
        framesWritten++
    }

    /**
     * Camera frames may be stamped with the boot clock instead of System.nanoTime(); find which
     * time base this encoder's timestamps use by comparing the first frame with "now".
     */
    private fun detectOffset(ptsUs: Long): Long {
        val nowUs = System.nanoTime() / 1000
        val bootDeltaUs = (SystemClock.elapsedRealtimeNanos() - System.nanoTime()) / 1000
        val best = listOf(0L, bootDeltaUs).minByOrNull { abs(ptsUs - it - nowUs) } ?: 0L
        return if (abs(ptsUs - best - nowUs) > 5_000_000L) ptsUs - nowUs else best
    }

    fun stop() {
        try {
            codec.signalEndOfInputStream()
        } catch (e: Exception) {
            Log.w(TAG, "$tag EOS failed", e)
        }
        eos.await(2, TimeUnit.SECONDS)
        try { codec.stop() } catch (e: Exception) { Log.w(TAG, "$tag stop failed", e) }
        try { codec.release() } catch (e: Exception) { Log.w(TAG, "$tag release failed", e) }
        inputSurface.release()
        thread.quitSafely()
    }

    companion object {
        private const val TAG = "VideoEncoder"
    }
}
