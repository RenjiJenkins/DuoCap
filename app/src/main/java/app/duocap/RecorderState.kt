package app.duocap

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.log10

/** Process-wide recording state shared by the service, the overlay and the main screen. */
object RecorderState {
    enum class Status { IDLE, STARTING, RECORDING, STOPPING }

    @Volatile
    var status = Status.IDLE
        private set

    @Volatile
    var recordingSinceElapsed = 0L
        private set

    /** Latest peak levels (0..1 linear), written by the capture threads. */
    @Volatile var micLeft = 0f
    @Volatile var micRight = 0f
    @Volatile var game = 0f
    @Volatile var micChannels = 0

    @Volatile
    var lastResult: String? = null
        private set

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    fun setStatus(s: Status) {
        if (s == Status.RECORDING) recordingSinceElapsed = SystemClock.elapsedRealtime()
        status = s
        notifyListeners()
    }

    fun finish(result: String) {
        lastResult = result
        resetLevels()
        status = Status.IDLE
        notifyListeners()
    }

    fun resetLevels() {
        micLeft = 0f; micRight = 0f; game = 0f; micChannels = 0
    }

    private fun notifyListeners() {
        main.post { listeners.forEach { it() } }
    }

    fun formatElapsed(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%02d:%02d", m, s)
    }
}

object Levels {
    /** Maps a linear peak (0..1) to a meter position using a -60..0 dBFS scale. */
    fun toMeter(peak: Float): Float {
        if (peak <= 0.00001f) return 0f
        val db = 20f * log10(peak)
        return ((db + 60f) / 60f).coerceIn(0f, 1f)
    }
}
