package app.duocap.capture

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.util.Log
import app.duocap.RecorderState
import kotlin.math.abs
import kotlin.math.max

/**
 * Captures what other apps are playing (the game in Chrome) through Android 10's
 * AudioPlaybackCapture and feeds it to the AAC encoder of screen.mp4.
 */
@SuppressLint("MissingPermission")
class GameAudioSource(
    projection: MediaProjection,
    private val clock: SessionClock,
    private val encoder: AacEncoder,
) {
    private val record: AudioRecord
    @Volatile private var running = false
    private var thread: Thread? = null

    init {
        val config = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        record = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(max(min * 4, 64 * 1024))
            .setAudioPlaybackCaptureConfig(config)
            .build()
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IllegalStateException("this phone refused to share other apps' audio")
        }
    }

    fun start() {
        running = true
        thread = Thread(::loop, "game-audio").apply { priority = Thread.MAX_PRIORITY; start() }
    }

    fun stop() {
        running = false
        val t = thread ?: run { record.release(); return }
        t.join(600)
        if (t.isAlive) {
            try { record.stop() } catch (_: Exception) {} // unblocks a pending read()
            t.join(1000)
        }
        thread = null
    }

    private fun loop() {
        val frameBytes = CHANNELS * 2
        val buf = ByteArray(1024 * frameBytes)
        val frameClock = AudioFrameClock(record, RATE)
        var framesRead = 0L
        var baseUs = -1L
        var framesSinceBase = 0L
        try {
            record.startRecording()
        } catch (e: Exception) {
            Log.e(TAG, "startRecording failed", e)
            record.release()
            return
        }
        while (running) {
            val n = record.read(buf, 0, buf.size)
            if (n <= 0) {
                if (n < 0) Thread.sleep(5)
                continue
            }
            val frames = n / frameBytes
            val startFrame = framesRead
            framesRead += frames
            RecorderState.game = peak(buf, n)

            val t0 = clock.t0Ns
            if (t0 < 0) continue
            val startNs = frameClock.frameTimeNs(startFrame)
                ?: (System.nanoTime() - frames * 1_000_000_000L / RATE)
            val clockRelUs = (startNs - t0) / 1000
            var skipFrames = 0
            if (baseUs < 0) {
                if (clockRelUs + frames * 1_000_000L / RATE <= 0) continue // entirely before T0
                if (clockRelUs < 0) {
                    skipFrames = (-clockRelUs * RATE / 1_000_000L).toInt().coerceIn(0, frames)
                    baseUs = 0
                } else {
                    baseUs = clockRelUs
                }
                framesSinceBase = 0
            } else {
                // If capture stalled (e.g. nothing was playing), jump to the real time again.
                val expectedUs = baseUs + framesSinceBase * 1_000_000L / RATE
                if (abs(clockRelUs - expectedUs) > 200_000L) {
                    baseUs = clockRelUs
                    framesSinceBase = 0
                }
            }
            val ptsUs = baseUs + framesSinceBase * 1_000_000L / RATE
            val off = skipFrames * frameBytes
            if (n - off > 0) encoder.encode(buf, off, n - off, ptsUs)
            framesSinceBase += frames - skipFrames
        }
        try { record.stop() } catch (_: Exception) {}
        record.release()
        RecorderState.game = 0f
    }

    private fun peak(b: ByteArray, len: Int): Float {
        var p = 0
        var i = 0
        while (i + 1 < len) {
            val s = abs(((b[i + 1].toInt() shl 8) or (b[i].toInt() and 0xFF)).toShort().toInt())
            if (s > p) p = s
            i += 2
        }
        return p / 32768f
    }

    companion object {
        private const val TAG = "GameAudio"
        const val RATE = 48_000
        const val CHANNELS = 2
    }
}
