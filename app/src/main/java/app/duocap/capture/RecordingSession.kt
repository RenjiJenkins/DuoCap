package app.duocap.capture

import android.content.Context
import android.hardware.camera2.CameraManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioManager
import android.media.projection.MediaProjection
import android.util.DisplayMetrics
import android.util.Log
import android.util.Size
import android.view.Surface
import android.view.WindowManager
import app.duocap.RecorderState
import app.duocap.RecordingConfig
import app.duocap.ui.OverlayController
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale

/**
 * One recording. Produces, in Download/DuoCap/<date_time>/:
 *  - screen.mp4  (screen + game audio)
 *  - camera.mp4  (front camera)
 *  - mic1.wav + mic2.wav, or a single mic.wav when only one mic had sound
 *  - session.txt (settings and sync offsets)
 * Every file starts at the same instant (T0), so they line up on an editor timeline.
 */
class RecordingSession(
    private val ctx: Context,
    private val cfg: RecordingConfig,
    private val projection: MediaProjection,
    private val overlay: OverlayController?,
) {
    private val clock = SessionClock()
    private val notes: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val name: String = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
    private val folder = OutputFolder(ctx, name)
    @Suppress("DEPRECATION")
    private val display = ctx.getSystemService(WindowManager::class.java).defaultDisplay

    // Screen + game audio
    private var screenFile: OutputFile? = null
    private var screenMuxer: SyncedMuxer? = null
    private var screenEncoder: VideoEncoder? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var gameEncoder: AacEncoder? = null
    private var gameSource: GameAudioSource? = null
    private var screenPlan: VideoSizes.Plan? = null

    // Camera
    private var cameraFile: OutputFile? = null
    private var cameraMuxer: SyncedMuxer? = null
    private var cameraEncoder: VideoEncoder? = null
    private var camera: CameraSource? = null
    private var cameraSize: Size? = null
    private var cameraRotation = 0

    // Microphones
    private var micSource: MicSource? = null
    private var micSink: MicSink? = null
    private var micFile1: OutputFile? = null
    private var micFile2: OutputFile? = null
    private var micDescription = "none"

    fun start() {
        startScreen()
        if (cfg.camera) {
            try {
                startCamera()
            } catch (e: Exception) {
                Log.e(TAG, "camera failed", e)
                notes += "Front camera not recorded: ${e.message}"
                discardCamera()
            }
        }
        try {
            startMic()
        } catch (e: Exception) {
            Log.e(TAG, "mic failed", e)
            notes += "Microphone not recorded: ${e.message}"
            discardMic()
        }
        // Let the camera's exposure settle and every stream reach a steady state.
        Thread.sleep(WARMUP_MS)
        clock.start()
        screenEncoder?.requestKeyFrame()
        cameraEncoder?.requestKeyFrame()
    }

    private fun startScreen() {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        display.getRealMetrics(metrics)
        val plan = VideoSizes.fitScreen(metrics.widthPixels, metrics.heightPixels, cfg.screenScale, cfg.screenFps)
        screenPlan = plan
        val file = folder.create("screen.mp4", "video/mp4").also { screenFile = it }
        val muxer = SyncedMuxer(file.fd, 0).also { screenMuxer = it }

        if (cfg.gameAudio) {
            var enc: AacEncoder? = null
            try {
                enc = AacEncoder(muxer, GameAudioSource.RATE, GameAudioSource.CHANNELS, 192_000)
                gameSource = GameAudioSource(projection, clock, enc)
                gameEncoder = enc
            } catch (e: Exception) {
                Log.e(TAG, "game audio unavailable", e)
                enc?.release()
                gameSource = null
                gameEncoder = null
                notes += "Game audio not recorded: ${e.message}"
            }
        }
        muxer.setExpectedTracks(if (gameEncoder != null) 2 else 1)

        val encoder = VideoEncoder(
            "screen", plan.width, plan.height, plan.fps,
            VideoSizes.bitrate(plan.width, plan.height, plan.fps, 0.12f),
            clock, muxer, repeatFrames = true,
        ).also { screenEncoder = it }
        encoder.start()
        gameEncoder?.start()
        virtualDisplay = projection.createVirtualDisplay(
            "DuoCap", plan.width, plan.height, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, encoder.inputSurface, null, null,
        ) ?: throw IllegalStateException("Android refused to share the screen")
        gameSource?.start()
    }

    private fun startCamera() {
        val manager = ctx.getSystemService(CameraManager::class.java)
        val id = CameraSource.frontCameraId(manager) ?: throw IllegalStateException("no front camera found")
        val chars = manager.getCameraCharacteristics(id)
        val size = CameraSource.chooseSize(chars, cfg.cameraHeight)
        cameraSize = size
        val displayDeg = when (display.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        // Front camera: the stored rotation is (sensor + display rotation) so the clip plays upright.
        cameraRotation = if (cfg.cameraRotation >= 0) cfg.cameraRotation
        else (CameraSource.sensorOrientation(chars) + displayDeg) % 360

        val file = folder.create("camera.mp4", "video/mp4").also { cameraFile = it }
        val muxer = SyncedMuxer(file.fd, cameraRotation).also { cameraMuxer = it }
        val encoder = VideoEncoder(
            "camera", size.width, size.height, CAMERA_FPS,
            VideoSizes.bitrate(size.width, size.height, CAMERA_FPS, 0.2f),
            clock, muxer, repeatFrames = false,
        ).also { cameraEncoder = it }
        encoder.start()

        var preview: Surface? = null
        if (overlay != null && cfg.overlayMode == app.duocap.OverlayMode.PREVIEW) {
            val texture = overlay.awaitPreviewTexture(2_000)
            if (texture != null) {
                texture.setDefaultBufferSize(size.width, size.height)
                preview = Surface(texture)
                overlay.setPreviewBufferSize(size)
            }
        }
        camera = CameraSource(
            ctx, id, CameraSource.chooseFpsRange(chars, CAMERA_FPS), encoder.inputSurface, preview,
        ) { msg -> notes += msg }.also { it.open() }
    }

    private fun startMic() {
        val am = ctx.getSystemService(AudioManager::class.java)
        val device = UsbMics.find(am)
        if (device == null) {
            notes += "No USB receiver was plugged in: used the phone's built-in mic."
        }
        val source = MicSource(device, clock) { l, r ->
            RecorderState.micLeft = l
            RecorderState.micRight = r
        }
        if (!source.prepare()) throw IllegalStateException("the microphone could not be opened")
        micSource = source
        RecorderState.micChannels = source.channelCount
        micDescription = "${if (device != null) UsbMics.name(device) else "Phone mic"} " +
            "(${source.channelCount} ch @ ${source.sampleRate} Hz)"

        val f1 = folder.create("mic1.wav", "audio/x-wav").also { micFile1 = it }
        val f2 = if (source.channelCount > 1) folder.create("mic2.wav", "audio/x-wav").also { micFile2 = it } else null
        val sink = MicSink(
            WavWriter(f1.parcelFd, source.sampleRate),
            f2?.let { WavWriter(it.parcelFd, source.sampleRate) },
        ).also { micSink = it }
        source.start(sink)
    }

    /** Stops everything, finalises the files and returns a human-readable summary. */
    fun stop(): String {
        val durationMs = if (clock.started) (System.nanoTime() - clock.t0Ns) / 1_000_000 else 0L

        safely { micSource?.stop() }
        safely { micSink?.close() }
        safely { gameSource?.stop() }
        safely { gameEncoder?.finish() }
        safely { camera?.close() }
        safely { cameraEncoder?.stop() }
        safely { cameraMuxer?.release() }
        safely { virtualDisplay?.release() }
        safely { screenEncoder?.stop() }
        safely { screenMuxer?.release() }
        safely { projection.stop() }

        val saved = mutableListOf<String>()
        finalizeVideo(screenFile, screenMuxer, "Screen", saved)
        finalizeVideo(cameraFile, cameraMuxer, "Camera", saved)
        finalizeMics(saved)
        if (saved.isNotEmpty()) writeSessionInfo(saved, durationMs)
        RecorderState.resetLevels()

        return buildString {
            if (saved.isEmpty()) {
                append("Nothing was saved.")
            } else {
                append("Saved ${RecorderState.formatElapsed(durationMs)} to Download/DuoCap/$name\n")
                append(saved.joinToString(", "))
            }
            synchronized(notes) { notes.forEach { append("\n• ").append(it) } }
        }
    }

    private fun finalizeVideo(file: OutputFile?, muxer: SyncedMuxer?, label: String, saved: MutableList<String>) {
        file ?: return
        if (muxer != null && muxer.samplesWritten > 0) {
            file.publish()
            saved += file.name
        } else {
            file.delete()
            notes += "$label video was empty and was not saved."
        }
    }

    private fun finalizeMics(saved: MutableList<String>) {
        val sink = micSink ?: return
        val f1 = micFile1 ?: return
        if (sink.framesWritten == 0L) {
            f1.delete(); micFile2?.delete()
            notes += "No microphone audio was captured."
            return
        }
        val decision = sink.decide(cfg.micMode)
        when (decision.keep) {
            MicSink.Keep.BOTH -> {
                f1.publish(); saved += f1.name
                micFile2?.let { it.publish(); saved += it.name }
            }
            MicSink.Keep.LEFT -> {
                micFile2?.delete()
                f1.publish("mic.wav"); saved += f1.name
            }
            MicSink.Keep.RIGHT -> {
                f1.delete()
                micFile2?.let { it.publish("mic.wav"); saved += it.name }
            }
            MicSink.Keep.SAFETY -> {
                f1.publish("mic.wav"); saved += f1.name
                micFile2?.let { it.publish("mic_backup.wav"); saved += it.name }
            }
        }
        notes += decision.note
    }

    private fun writeSessionInfo(saved: List<String>, durationMs: Long) {
        val screenStartUs = listOfNotNull(
            screenEncoder?.firstWrittenUs?.takeIf { it >= 0 },
            gameEncoder?.firstWrittenUs?.takeIf { it >= 0 },
        ).minOrNull()
        val camStartUs = cameraEncoder?.firstWrittenUs?.takeIf { it >= 0 }
        val text = buildString {
            appendLine("DuoCap session $name")
            appendLine("Length: ${RecorderState.formatElapsed(durationMs)}")
            appendLine("Files: ${saved.joinToString(", ")}")
            appendLine()
            screenPlan?.let { appendLine("Screen: ${it.width}x${it.height} @ ${it.fps} fps, game audio: ${if (gameEncoder != null) "yes" else "no"}") }
            cameraSize?.let { appendLine("Camera: ${it.width}x${it.height} @ $CAMERA_FPS fps, rotation $cameraRotation°") }
            appendLine("Mic: $micDescription")
            appendLine()
            appendLine("Sync: every file starts at the same moment. To line them up exactly, place each")
            appendLine("file on your editor timeline at this offset:")
            if (micSink != null) appendLine("  mic wav files  +0 ms")
            screenStartUs?.let { appendLine("  screen.mp4     +${it / 1000} ms") }
            camStartUs?.let { appendLine("  camera.mp4     +${it / 1000} ms") }
            synchronized(notes) {
                if (notes.isNotEmpty()) {
                    appendLine()
                    appendLine("Notes:")
                    notes.forEach { appendLine("  - $it") }
                }
            }
        }
        folder.writeText("session.txt", text)
    }

    private fun discardCamera() {
        safely { camera?.close() }
        safely { cameraEncoder?.stop() }
        safely { cameraMuxer?.release() }
        safely { cameraFile?.delete() }
        camera = null; cameraEncoder = null; cameraMuxer = null; cameraFile = null; cameraSize = null
    }

    private fun discardMic() {
        safely { micSource?.stop() }
        safely { micSink?.close() }
        safely { micFile1?.delete() }
        safely { micFile2?.delete() }
        micSource = null; micSink = null; micFile1 = null; micFile2 = null
    }

    private inline fun safely(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.w(TAG, "cleanup step failed", e)
        }
    }

    companion object {
        private const val TAG = "RecordingSession"
        private const val WARMUP_MS = 800L
        private const val CAMERA_FPS = 30
    }
}
