package app.duocap.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import app.duocap.R
import app.duocap.RecorderState
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max

/**
 * Draggable floating bubble shown over Chrome: camera preview, timer and stop button.
 * Note that it is part of the screen, so it also appears in screen.mp4. Use the minimize
 * button to shrink it to a small pill once you have framed yourself.
 */
class OverlayController(
    private val ctx: Context,
    private val withPreview: Boolean,
    private val onStop: () -> Unit,
) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val density = ctx.resources.displayMetrics.density
    private var root: View? = null
    private var container: FrameLayout? = null
    private var texture: TextureView? = null
    private var timer: TextView? = null
    private var dot: View? = null
    private val ready = CountDownLatch(1)
    @Volatile private var surfaceTexture: SurfaceTexture? = null
    private var bufferSize: Size? = null
    private var minimized = false
    private var previewW = 0
    private var previewH = 0

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        // TextureView needs a hardware-accelerated window; service windows aren't by default.
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = dp(12)
        y = dp(120)
    }

    private val tick = object : Runnable {
        override fun run() {
            val st = RecorderState.status
            timer?.text = when (st) {
                RecorderState.Status.RECORDING ->
                    RecorderState.formatElapsed(SystemClock.elapsedRealtime() - RecorderState.recordingSinceElapsed)
                RecorderState.Status.STOPPING -> "Saving"
                else -> "…"
            }
            val blinkOn = (SystemClock.uptimeMillis() / 500) % 2 == 0L
            dot?.alpha = if (st == RecorderState.Status.RECORDING && blinkOn) 1f else 0.3f
            main.postDelayed(this, 500)
        }
    }

    /** Call on the main thread. */
    fun show() {
        val view = LayoutInflater.from(ContextThemeWrapper(ctx, R.style.Theme_DuoCap))
            .inflate(R.layout.overlay_bubble, null)
        container = view.findViewById(R.id.preview_container)
        texture = view.findViewById(R.id.preview)
        timer = view.findViewById(R.id.timer)
        dot = view.findViewById(R.id.rec_dot)
        view.findViewById<View>(R.id.btn_stop).setOnClickListener { onStop() }
        val minimize = view.findViewById<ImageButton>(R.id.btn_minimize)

        if (withPreview) {
            val landscape = rotation() == Surface.ROTATION_90 || rotation() == Surface.ROTATION_270
            previewW = dp(if (landscape) 160 else 90)
            previewH = dp(if (landscape) 90 else 160)
            setContainerSize(previewW, previewH)
            texture?.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    surfaceTexture = st
                    applyTransform()
                    ready.countDown()
                }

                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = applyTransform()
                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean = true
                override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
            }
            minimize.setOnClickListener {
                minimized = !minimized
                // Keep the TextureView alive (1x1) so the camera keeps its output.
                if (minimized) setContainerSize(1, 1) else setContainerSize(previewW, previewH)
                minimize.setImageResource(if (minimized) R.drawable.ic_expand else R.drawable.ic_minimize)
            }
        } else {
            container?.visibility = View.GONE
            minimize.visibility = View.GONE
            ready.countDown()
        }

        enableDrag(view)
        wm.addView(view, params)
        root = view
        main.post(tick)
    }

    /** Called from the session thread; waits until the preview surface exists. */
    fun awaitPreviewTexture(timeoutMs: Long): SurfaceTexture? {
        ready.await(timeoutMs, TimeUnit.MILLISECONDS)
        return surfaceTexture
    }

    fun setPreviewBufferSize(size: Size) {
        main.post {
            bufferSize = size
            applyTransform()
        }
    }

    fun hide() {
        main.removeCallbacks(tick)
        root?.let { runCatching { wm.removeView(it) } }
        root = null
        ready.countDown()
    }

    private fun setContainerSize(w: Int, h: Int) {
        val c = container ?: return
        c.layoutParams = c.layoutParams.apply {
            width = w
            height = h
        }
    }

    @Suppress("DEPRECATION")
    private fun rotation(): Int = wm.defaultDisplay.rotation

    /** Camera2Basic-style transform so the preview is upright in landscape too. */
    private fun applyTransform() {
        val tv = texture ?: return
        val size = bufferSize ?: return
        val viewW = tv.width.toFloat()
        val viewH = tv.height.toFloat()
        if (viewW <= 1f || viewH <= 1f) return
        val rot = rotation()
        val matrix = Matrix()
        val viewRect = RectF(0f, 0f, viewW, viewH)
        val bufferRect = RectF(0f, 0f, size.height.toFloat(), size.width.toFloat())
        val cx = viewRect.centerX()
        val cy = viewRect.centerY()
        if (rot == Surface.ROTATION_90 || rot == Surface.ROTATION_270) {
            bufferRect.offset(cx - bufferRect.centerX(), cy - bufferRect.centerY())
            matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
            val scale = max(viewH / size.height, viewW / size.width)
            matrix.postScale(scale, scale, cx, cy)
            matrix.postRotate(90f * (rot - 2), cx, cy)
        } else if (rot == Surface.ROTATION_180) {
            matrix.postRotate(180f, cx, cy)
        }
        tv.setTransform(matrix)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun enableDrag(v: View) {
        var startX = 0
        var startY = 0
        var downX = 0f
        var downY = 0f
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x; startY = params.y
                    downX = e.rawX; downY = e.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (e.rawX - downX).toInt()
                    params.y = startY + (e.rawY - downY).toInt()
                    root?.let { runCatching { wm.updateViewLayout(it, params) } }
                    true
                }
                else -> false
            }
        }
    }

    private fun dp(v: Int): Int = (v * density).toInt()
}
