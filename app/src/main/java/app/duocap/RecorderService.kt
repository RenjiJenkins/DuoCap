package app.duocap

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.IntentCompat
import app.duocap.capture.RecordingSession
import app.duocap.ui.OverlayController

/**
 * Foreground service that owns the recording, so screen, camera and mics keep running while
 * you play in Chrome.
 */
class RecorderService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = HandlerThread("session").apply { start() }
    private val workerHandler = Handler(worker.looper)

    @Volatile private var started = false
    @Volatile private var stopping = false
    private var finished = false
    private var session: RecordingSession? = null
    private var overlay: OverlayController? = null
    private var projection: MediaProjection? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                goForeground("Starting…")
                if (started) return START_NOT_STICKY
                started = true
                val code = intent.getIntExtra(EXTRA_CODE, 0)
                val data = IntentCompat.getParcelableExtra(intent, EXTRA_DATA, Intent::class.java)
                if (data == null) fail("Screen capture permission was missing. Try again.")
                else beginRecording(code, data)
            }
            ACTION_STOP -> if (started) requestStop() else stopSelf()
            else -> if (!started) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun beginRecording(code: Int, data: Intent) {
        val cfg = Prefs.load(this)
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val proj = try {
            mpm.getMediaProjection(code, data)
        } catch (e: Exception) {
            Log.e(TAG, "getMediaProjection failed", e)
            null
        }
        if (proj == null) {
            fail("Screen capture permission expired. Try again.")
            return
        }
        projection = proj
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() = requestStop()
        }, mainHandler)

        val ov = if (cfg.overlayMode != OverlayMode.NONE && Settings.canDrawOverlays(this)) {
            try {
                val withPreview = cfg.camera && cfg.overlayMode == OverlayMode.PREVIEW
                OverlayController(this, withPreview, ::requestStop).also { it.show() }
            } catch (e: Exception) {
                Log.w(TAG, "overlay failed", e)
                null
            }
        } else {
            null
        }
        overlay = ov

        workerHandler.post {
            val s = RecordingSession(this, cfg, proj, ov)
            session = s
            try {
                s.start()
                mainHandler.post {
                    if (!stopping) {
                        RecorderState.setStatus(RecorderState.Status.RECORDING)
                        updateNotification("Tap Stop to finish and save.")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "start failed", e)
                stopping = true // so the projection's onStop callback doesn't start a second stop
                runCatching { s.stop() }
                session = null
                mainHandler.post { fail("Could not start recording: ${e.message}") }
            }
        }
    }

    private fun requestStop() {
        if (stopping || !started) return
        stopping = true
        RecorderState.setStatus(RecorderState.Status.STOPPING)
        updateNotification("Saving…")
        workerHandler.post {
            val summary = try {
                session?.stop() ?: "Recording cancelled."
            } catch (e: Exception) {
                Log.e(TAG, "stop failed", e)
                "Error while saving: ${e.message}"
            }
            session = null
            mainHandler.post { finishWith(summary, success = true) }
        }
    }

    private fun fail(message: String) {
        stopping = true
        runCatching { projection?.stop() }
        finishWith(message, success = false)
    }

    private fun finishWith(summary: String, success: Boolean) {
        if (finished) return
        finished = true
        overlay?.hide()
        overlay = null
        RecorderState.finish(summary)
        stopForeground(STOP_FOREGROUND_REMOVE)
        showDoneNotification(if (success) "Recording saved" else "Recording failed", summary)
        stopSelf()
    }

    override fun onDestroy() {
        // If Android kills the service while recording, still try to finish the files.
        session?.let { s ->
            session = null
            runCatching { s.stop() }
        }
        overlay?.hide()
        worker.quitSafely()
        super.onDestroy()
    }

    // ---- Notifications ----

    private fun goForeground(text: String) {
        createChannels()
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (granted(Manifest.permission.CAMERA)) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            if (granted(Manifest.permission.RECORD_AUDIO)) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        startForeground(NOTIF_ID, buildNotification(text), type)
    }

    private fun updateNotification(text: String) {
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text)) }
    }

    private fun buildNotification(text: String): Notification {
        val stop = PendingIntent.getService(
            this, 1, Intent(this, RecorderService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_RECORDING)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("DuoCap")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setContentIntent(openAppIntent())
            .addAction(R.drawable.ic_stop, "Stop", stop)
            .build()
    }

    private fun showDoneNotification(title: String, text: String) {
        val n = NotificationCompat.Builder(this, CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle(title)
            .setContentText(text.lineSequence().firstOrNull() ?: text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .build()
        runCatching { getSystemService(NotificationManager::class.java).notify(DONE_ID, n) }
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        // Lowest importance: no sound, no pop-up, and the icon is hidden from the status bar where
        // the system allows it (some Android versions raise foreground-service channels to LOW).
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RECORDING, "Recording (quiet)", NotificationManager.IMPORTANCE_MIN).apply {
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_SECRET
            },
        )
        nm.deleteNotificationChannel(OLD_CHANNEL_RECORDING)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_DONE, "Finished recordings", NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    companion object {
        private const val TAG = "RecorderService"
        private const val ACTION_START = "app.duocap.START"
        private const val ACTION_STOP = "app.duocap.STOP"
        private const val EXTRA_CODE = "code"
        private const val EXTRA_DATA = "data"
        private const val CHANNEL_RECORDING = "recording_quiet"
        private const val OLD_CHANNEL_RECORDING = "recording"
        private const val CHANNEL_DONE = "done"
        private const val NOTIF_ID = 1
        private const val DONE_ID = 2

        fun start(ctx: Context, resultCode: Int, data: Intent) {
            ctx.startForegroundService(
                Intent(ctx, RecorderService::class.java)
                    .setAction(ACTION_START)
                    .putExtra(EXTRA_CODE, resultCode)
                    .putExtra(EXTRA_DATA, data),
            )
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, RecorderService::class.java).setAction(ACTION_STOP))
        }
    }
}
