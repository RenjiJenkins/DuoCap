package app.duocap.capture

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.MediaCodec
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Front camera via Camera2. It sends frames to the encoder and, optionally, to the floating
 * preview bubble. It keeps running while Chrome is in front because the app holds a
 * foreground service.
 */
@SuppressLint("MissingPermission")
class CameraSource(
    ctx: Context,
    private val cameraId: String,
    private val fpsRange: Range<Int>?,
    private val encoderSurface: Surface,
    private val previewSurface: Surface?,
    private val onError: (String) -> Unit,
) {
    private val manager = ctx.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("camera").apply { start() }
    private val handler = Handler(thread.looper)
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    @Volatile private var closed = false

    private val stateCallback = object : CameraDevice.StateCallback() {
        override fun onOpened(d: CameraDevice) {
            if (closed) { d.close(); return }
            device = d
            createSession(d)
        }

        override fun onDisconnected(d: CameraDevice) {
            d.close()
            device = null
            if (!closed) onError("Camera was taken by another app; the camera video stops at that point.")
        }

        override fun onError(d: CameraDevice, error: Int) {
            d.close()
            device = null
            if (!closed) onError("Camera error $error; the camera video stops at that point.")
        }
    }

    fun open() {
        manager.openCamera(cameraId, stateCallback, handler)
    }

    private fun createSession(d: CameraDevice) {
        val targets = listOfNotNull(encoderSurface, previewSurface)
        try {
            @Suppress("DEPRECATION")
            d.createCaptureSession(targets, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (closed) { s.close(); return }
                    session = s
                    try {
                        val req = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                            targets.forEach { addTarget(it) }
                            set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                            fpsRange?.let { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
                        }
                        s.setRepeatingRequest(req.build(), null, handler)
                    } catch (e: Exception) {
                        Log.e(TAG, "repeating request failed", e)
                        onError("Camera could not start: ${e.message}")
                    }
                }

                override fun onConfigureFailed(s: CameraCaptureSession) {
                    onError("Camera could not start at this resolution. Try 720p.")
                }
            }, handler)
        } catch (e: Exception) {
            Log.e(TAG, "createCaptureSession failed", e)
            onError("Camera could not start: ${e.message}")
        }
    }

    fun close() {
        closed = true
        val done = CountDownLatch(1)
        handler.post {
            try { session?.close() } catch (_: Exception) {}
            try { device?.close() } catch (_: Exception) {}
            session = null
            device = null
            done.countDown()
        }
        done.await(2, TimeUnit.SECONDS)
        thread.quitSafely()
    }

    companion object {
        private const val TAG = "CameraSource"

        fun frontCameraId(manager: CameraManager): String? = manager.cameraIdList.firstOrNull {
            manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) ==
                CameraCharacteristics.LENS_FACING_FRONT
        }

        /** Prefers an exact 16:9 size at the requested height (e.g. 1280x720). */
        fun chooseSize(chars: CameraCharacteristics, targetHeight: Int): Size {
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = map?.getOutputSizes(MediaCodec::class.java)?.toList().orEmpty()
                .filter { VideoSizes.supports(it.width, it.height) }
            val targetWidth = targetHeight * 16 / 9
            sizes.firstOrNull { it.width == targetWidth && it.height == targetHeight }?.let { return it }
            sizes.filter { it.height <= targetHeight && abs(it.width.toFloat() / it.height - 16f / 9f) < 0.02f }
                .maxByOrNull { it.width * it.height }?.let { return it }
            return sizes.filter { it.height <= targetHeight }.maxByOrNull { it.width * it.height }
                ?: Size(1280, 720)
        }

        /** Prefers a fixed range such as [30, 30] for smooth video. */
        fun chooseFpsRange(chars: CameraCharacteristics, fps: Int): Range<Int>? {
            val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: return null
            return ranges.filter { it.upper == fps }.maxByOrNull { it.lower }
                ?: ranges.filter { it.upper <= fps }.maxByOrNull { it.upper * 1000 + it.lower }
                ?: ranges.firstOrNull()
        }

        fun sensorOrientation(chars: CameraCharacteristics): Int =
            chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 270
    }
}
