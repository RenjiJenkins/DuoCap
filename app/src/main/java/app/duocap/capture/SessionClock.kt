package app.duocap.capture

import android.media.AudioRecord
import android.media.AudioTimestamp

/**
 * Shared start time ("T0") for every stream in a session, in the System.nanoTime() time base.
 * Before T0 the streams run but discard their data, so all files start at the same moment.
 */
class SessionClock {
    @Volatile
    var t0Ns: Long = -1L
        private set

    val started: Boolean get() = t0Ns >= 0

    fun start() {
        t0Ns = System.nanoTime()
    }
}

/** Maps an AudioRecord frame index to System.nanoTime(), when the device reports timestamps. */
class AudioFrameClock(private val record: AudioRecord, private val sampleRate: Int) {
    private val ts = AudioTimestamp()
    private var failures = 0

    fun frameTimeNs(frameIndex: Long): Long? {
        if (failures > 20) return null
        return try {
            val ok = record.getTimestamp(ts, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS
            if (ok && ts.nanoTime > 0) {
                ts.nanoTime + (frameIndex - ts.framePosition) * 1_000_000_000L / sampleRate
            } else {
                failures++
                null
            }
        } catch (e: Exception) {
            failures++
            null
        }
    }
}
