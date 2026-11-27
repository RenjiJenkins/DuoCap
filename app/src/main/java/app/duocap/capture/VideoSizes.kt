package app.duocap.capture

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import kotlin.math.max
import kotlin.math.roundToInt

/** Picks sizes, frame rates and bitrates the phone's H.264 encoder actually supports. */
object VideoSizes {
    const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC

    data class Plan(val width: Int, val height: Int, val fps: Int)

    private val encoderInfo: MediaCodecInfo? by lazy {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(MIME, ignoreCase = true) }
        }
    }

    val encoderName: String? get() = encoderInfo?.name

    private val caps: MediaCodecInfo.VideoCapabilities?
        get() = try {
            encoderInfo?.getCapabilitiesForType(MIME)?.videoCapabilities
        } catch (e: Exception) {
            null
        }

    fun supports(w: Int, h: Int): Boolean = caps?.isSizeSupported(w, h) ?: true

    /** Scales the screen size down until the encoder accepts it, keeping the aspect ratio. */
    fun fitScreen(rawW: Int, rawH: Int, scale: Float, fps: Int): Plan {
        val c = caps
        var s = scale
        repeat(40) {
            val w = align(rawW * s)
            val h = align(rawH * s)
            if (c == null || c.isSizeSupported(w, h)) {
                val okFps = if (c == null || c.areSizeAndRateSupported(w, h, fps.toDouble())) fps else 30
                return Plan(w, h, okFps)
            }
            s *= 0.92f
        }
        return if (rawW < rawH) Plan(720, 1280, 30) else Plan(1280, 720, 30)
    }

    fun bitrate(w: Int, h: Int, fps: Int, bitsPerPixel: Float): Int =
        (w.toLong() * h * fps * bitsPerPixel).toLong().coerceIn(2_000_000L, 24_000_000L).toInt()

    private fun align(v: Float): Int = max(16, (v.roundToInt() / 16) * 16)
}
