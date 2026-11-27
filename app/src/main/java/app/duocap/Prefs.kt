package app.duocap

import android.content.Context

/** How the DJI receiver's two channels are turned into files. */
enum class MicMode {
    /** Keep two tracks only when two mics really had sound; otherwise save one `mic.wav`. */
    AUTO,

    /** Always save a single track (the louder channel). */
    ONE,

    /** Always save `mic1.wav` and `mic2.wav`, even if one is silent. */
    TWO,
}

/** What DuoCap draws on top of other apps while recording. */
enum class OverlayMode {
    /** Nothing on screen. Stop from the notification. */
    NONE,

    /** A small draggable timer + stop button. */
    STOP_BUTTON,

    /** Stop button plus a live camera preview. */
    PREVIEW,
}

data class RecordingConfig(
    val screenScaleIndex: Int = 0,
    val screenFpsIndex: Int = 0,
    val gameAudio: Boolean = true,
    val camera: Boolean = true,
    val cameraResIndex: Int = 0,
    val overlayMode: OverlayMode = OverlayMode.NONE,
    val cameraRotationIndex: Int = 0,
    val micMode: MicMode = MicMode.AUTO,
    val openUrlAfterStart: Boolean = true,
    val url: String = "https://cuisigo.ca",
) {
    val screenScale: Float get() = Prefs.SCREEN_SCALES.getOrElse(screenScaleIndex) { 1f }
    val screenFps: Int get() = Prefs.SCREEN_FPS.getOrElse(screenFpsIndex) { 30 }
    val cameraHeight: Int get() = Prefs.CAMERA_HEIGHTS.getOrElse(cameraResIndex) { 720 }

    /** Rotation stored in camera.mp4, or -1 to work it out from the phone's orientation. */
    val cameraRotation: Int get() = Prefs.CAMERA_ROTATIONS.getOrElse(cameraRotationIndex) { -1 }
}

object Prefs {
    val SCREEN_SCALES = floatArrayOf(1f, 0.75f, 0.5f)
    val SCREEN_SCALE_LABELS = listOf("Native (sharpest)", "75%", "50% (lightest)")
    val SCREEN_FPS = intArrayOf(30, 60)
    val SCREEN_FPS_LABELS = listOf("30 fps", "60 fps")
    val CAMERA_HEIGHTS = intArrayOf(720, 1080)
    val CAMERA_HEIGHT_LABELS = listOf("720p", "1080p")
    val CAMERA_ROTATIONS = intArrayOf(-1, 0, 90, 180, 270)
    val CAMERA_ROTATION_LABELS = listOf("Automatic", "0°", "90°", "180°", "270°")
    val OVERLAY_MODE_LABELS = listOf(
        "Nothing (clean screen)",
        "Small stop button",
        "Stop button + camera preview",
    )
    val MIC_MODE_LABELS = listOf(
        "Automatic (1 or 2 mics)",
        "Always 1 track",
        "Always 2 tracks",
    )

    private const val FILE = "duocap"

    fun load(ctx: Context): RecordingConfig {
        val p = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val d = RecordingConfig()
        return RecordingConfig(
            screenScaleIndex = p.getInt("screenScale", d.screenScaleIndex),
            screenFpsIndex = p.getInt("screenFps", d.screenFpsIndex),
            gameAudio = p.getBoolean("gameAudio", d.gameAudio),
            camera = p.getBoolean("camera", d.camera),
            cameraResIndex = p.getInt("cameraRes", d.cameraResIndex),
            overlayMode = runCatching { OverlayMode.valueOf(p.getString("overlayMode", null) ?: "NONE") }
                .getOrDefault(OverlayMode.NONE),
            cameraRotationIndex = p.getInt("cameraRotation", d.cameraRotationIndex),
            micMode = runCatching { MicMode.valueOf(p.getString("micMode", null) ?: "AUTO") }
                .getOrDefault(MicMode.AUTO),
            openUrlAfterStart = p.getBoolean("openUrl", d.openUrlAfterStart),
            url = p.getString("url", d.url) ?: d.url,
        )
    }

    fun save(ctx: Context, c: RecordingConfig) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putInt("screenScale", c.screenScaleIndex)
            .putInt("screenFps", c.screenFpsIndex)
            .putBoolean("gameAudio", c.gameAudio)
            .putBoolean("camera", c.camera)
            .putInt("cameraRes", c.cameraResIndex)
            .putString("overlayMode", c.overlayMode.name)
            .putInt("cameraRotation", c.cameraRotationIndex)
            .putString("micMode", c.micMode.name)
            .putBoolean("openUrl", c.openUrlAfterStart)
            .putString("url", c.url)
            .apply()
    }
}
