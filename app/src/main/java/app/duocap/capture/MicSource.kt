package app.duocap.capture

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Records the USB receiver (or the phone mic if none is plugged in). Asks for stereo first so
 * both DJI transmitters come through on separate channels, and falls back gracefully.
 *
 * With [clock] = null it only reports levels (used by the main screen's meters).
 */
@SuppressLint("MissingPermission")
class MicSource(
    private val device: AudioDeviceInfo?,
    private val clock: SessionClock?,
    private val onLevels: (left: Float, right: Float) -> Unit,
) {
    var channelCount = 0
        private set
    var sampleRate = 0
        private set

    private var record: AudioRecord? = null
    @Volatile private var running = false
    private var thread: Thread? = null
    private var sink: MicSink? = null

    fun prepare(): Boolean {
        val attempts = listOf(
            48_000 to AudioFormat.CHANNEL_IN_STEREO,
            44_100 to AudioFormat.CHANNEL_IN_STEREO,
            48_000 to AudioFormat.CHANNEL_IN_MONO,
            44_100 to AudioFormat.CHANNEL_IN_MONO,
        )
        for ((rate, mask) in attempts) {
            val min = AudioRecord.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) continue
            val r = try {
                AudioRecord(MediaRecorder.AudioSource.MIC, rate, mask, AudioFormat.ENCODING_PCM_16BIT, max(min * 4, rate * 2))
            } catch (e: Exception) {
                null
            } ?: continue
            if (r.state != AudioRecord.STATE_INITIALIZED) {
                r.release()
                continue
            }
            if (device != null) r.setPreferredDevice(device)
            record = r
            channelCount = r.channelCount
            sampleRate = r.sampleRate
            return true
        }
        return false
    }

    fun start(sink: MicSink?) {
        this.sink = sink
        running = true
        thread = Thread(::loop, "mic").apply { priority = Thread.MAX_PRIORITY; start() }
    }

    fun stop() {
        running = false
        val t = thread
        if (t == null) {
            record?.release()
            record = null
            return
        }
        t.join(600)
        if (t.isAlive) {
            try { record?.stop() } catch (_: Exception) {}
            t.join(1000)
        }
        thread = null
    }

    private fun loop() {
        val r = record ?: return
        val ch = channelCount
        val framesPerRead = sampleRate / 50 // 20 ms
        val buf = ShortArray(framesPerRead * ch)
        val frameClock = AudioFrameClock(r, sampleRate)
        var framesRead = 0L
        var aligned = false
        try {
            r.startRecording()
        } catch (e: Exception) {
            Log.e(TAG, "startRecording failed", e)
            r.release()
            record = null
            return
        }
        while (running) {
            val n = r.read(buf, 0, buf.size)
            if (n <= 0) {
                // Negative = error (e.g. receiver unplugged). Keep trying; Android usually re-routes.
                if (n < 0) Thread.sleep(10)
                continue
            }
            val frames = n / ch
            val startFrame = framesRead
            framesRead += frames
            reportLevels(buf, frames, ch)

            val s = sink ?: continue
            val t0 = clock?.t0Ns ?: continue
            if (t0 < 0) continue

            val startNs = frameClock.frameTimeNs(startFrame)
                ?: (System.nanoTime() - frames * 1_000_000_000L / sampleRate)
            val relFrames = (startNs - t0) * sampleRate / 1_000_000_000L
            var skip = 0
            if (!aligned) {
                if (relFrames + frames <= 0) continue // entirely before T0
                if (relFrames < 0) {
                    skip = (-relFrames).toInt().coerceIn(0, frames)
                } else {
                    // Starts a few ms after T0: pad so the WAV begins exactly at T0.
                    s.writeSilence(min(relFrames, sampleRate.toLong()).toInt())
                }
                aligned = true
            } else {
                // After a real stall (> 250 ms missing) pad with silence to stay in sync.
                val gap = relFrames - s.framesWritten
                if (gap > sampleRate / 4) s.writeSilence(min(gap, sampleRate * 5L).toInt())
            }
            s.write(buf, skip, frames, ch)
        }
        try { r.stop() } catch (_: Exception) {}
        r.release()
        record = null
    }

    private fun reportLevels(buf: ShortArray, frames: Int, ch: Int) {
        var pl = 0
        var pr = 0
        var i = 0
        val end = frames * ch
        while (i < end) {
            val a = abs(buf[i].toInt())
            if (a > pl) pl = a
            if (ch > 1) {
                val b = abs(buf[i + 1].toInt())
                if (b > pr) pr = b
            }
            i += ch
        }
        if (ch == 1) pr = pl
        onLevels(pl / 32768f, pr / 32768f)
    }

    companion object {
        private const val TAG = "MicSource"
    }
}
