package app.duocap.capture

import app.duocap.MicMode
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Splits the receiver's stereo stream into one WAV per channel. In stereo mode a DJI receiver
 * puts transmitter 1 on the left channel and transmitter 2 on the right.
 *
 * It also measures each channel so that, at the end, a silent channel (only one mic connected)
 * or two identical channels (receiver in mono/merged mode) can be collapsed into one file
 * instead of leaving an empty track.
 */
class MicSink(private val left: WavWriter, private val right: WavWriter?) {
    /** SAFETY = the same mic twice, the second copy quieter (DJI "Mono Safety Track" mode). */
    enum class Keep { BOTH, LEFT, RIGHT, SAFETY }

    data class Decision(val keep: Keep, val note: String)

    private var l = ShortArray(0)
    private var r = ShortArray(0)
    private var energyL = 0.0
    private var energyR = 0.0
    private var energyDiff = 0.0
    private var energyLR = 0.0
    private var peakL = 0
    private var peakR = 0

    var framesWritten = 0L
        private set

    fun write(interleaved: ShortArray, startFrame: Int, frames: Int, channels: Int) {
        val count = frames - startFrame
        if (count <= 0) return
        if (l.size < count) { l = ShortArray(count); r = ShortArray(count) }
        for (i in 0 until count) {
            val idx = (startFrame + i) * channels
            val a = interleaved[idx]
            val b = if (channels > 1) interleaved[idx + 1] else a
            l[i] = a
            r[i] = b
            val ai = a.toInt()
            val bi = b.toInt()
            energyL += (ai * ai).toDouble()
            energyR += (bi * bi).toDouble()
            val d = ai - bi
            energyDiff += (d * d).toDouble()
            energyLR += (ai * bi).toDouble()
            if (abs(ai) > peakL) peakL = abs(ai)
            if (abs(bi) > peakR) peakR = abs(bi)
        }
        left.write(l, count)
        right?.write(r, count)
        framesWritten += count
    }

    fun writeSilence(frames: Int) {
        if (frames <= 0) return
        left.writeSilence(frames)
        right?.writeSilence(frames)
        framesWritten += frames
    }

    fun close() {
        left.close()
        right?.close()
    }

    fun decide(mode: MicMode): Decision {
        if (right == null) return Decision(Keep.LEFT, "Receiver sent one channel: saved one mic track.")
        val silentL = peakL < SILENT_PEAK
        val silentR = peakR < SILENT_PEAK
        val maxEnergy = max(energyL, energyR)
        val identical = maxEnergy > 0 && energyDiff / maxEnergy < 0.001
        // Two different mics never correlate this strongly, even in the same room.
        val sameSource = energyL > 0 && energyR > 0 && energyLR / sqrt(energyL * energyR) > 0.98
        return when (mode) {
            MicMode.TWO -> Decision(Keep.BOTH, "Saved both mic tracks (setting: always 2 tracks).")
            MicMode.ONE -> if (energyR > energyL) {
                Decision(Keep.RIGHT, "Saved one mic track (setting: always 1 track; used the louder channel).")
            } else {
                Decision(Keep.LEFT, "Saved one mic track (setting: always 1 track; used the louder channel).")
            }
            MicMode.AUTO -> when {
                silentL && silentR -> Decision(Keep.LEFT, "Both mic channels were silent. Check that the transmitters are on and linked.")
                identical -> Decision(Keep.LEFT, "Both channels carried the same audio (receiver in mono/merged mode): saved one mic track.")
                sameSource -> Decision(Keep.SAFETY, "Receiver is in safety-track mode: saved mic.wav plus a quieter mic_backup.wav to use if mic.wav clips.")
                silentR -> Decision(Keep.LEFT, "Only mic 1 had sound: saved one mic track.")
                silentL -> Decision(Keep.RIGHT, "Only mic 2 had sound: saved one mic track.")
                else -> Decision(Keep.BOTH, "Two mics detected: saved them as separate tracks.")
            }
        }
    }

    companion object {
        /** About -50 dBFS. A connected mic in a normal room peaks well above this. */
        private const val SILENT_PEAK = 104
    }
}
