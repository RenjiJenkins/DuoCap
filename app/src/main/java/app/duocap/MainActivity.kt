package app.duocap

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import app.duocap.capture.MicSource
import app.duocap.capture.UsbMics
import app.duocap.ui.LevelMeterView
import kotlin.math.max

class MainActivity : AppCompatActivity() {
    private lateinit var recordButton: Button
    private lateinit var overlayButton: Button
    private lateinit var status: TextView
    private lateinit var lastResult: TextView
    private lateinit var micDevice: TextView
    private lateinit var labelMic2: TextView
    private lateinit var meterMic1: LevelMeterView
    private lateinit var meterMic2: LevelMeterView
    private lateinit var meterGame: LevelMeterView
    private lateinit var settingsViews: List<View>

    private var cfg = RecordingConfig()
    private val ui = Handler(Looper.getMainLooper())
    private val audioManager by lazy { getSystemService(AudioManager::class.java) }

    private var monitor: MicSource? = null
    @Volatile private var monitorL = 0f
    @Volatile private var monitorR = 0f
    private var shownL = 0f
    private var shownR = 0f
    private var shownG = 0f
    private var pendingStart = false
    private var resumed = false
    private var urlWatcherAdded = false

    private val stateListener: () -> Unit = { refreshState() }

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = onDevicesChanged()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = onDevicesChanged()
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (result[Manifest.permission.CAMERA] == false && cfg.camera) {
                Toast.makeText(this, "Camera permission denied: the front camera will be turned off.", Toast.LENGTH_LONG).show()
                updateConfig(cfg.copy(camera = false))
                bindSettings()
            }
            startMonitorIfPossible()
            refreshMicDevice()
            if (pendingStart) {
                pendingStart = false
                if (granted(Manifest.permission.RECORD_AUDIO)) launchCapture()
                else Toast.makeText(this, "DuoCap needs the microphone permission to record.", Toast.LENGTH_LONG).show()
            }
        }

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            val data = res.data
            if (res.resultCode == RESULT_OK && data != null) {
                RecorderState.setStatus(RecorderState.Status.STARTING)
                RecorderService.start(this, res.resultCode, data)
                if (cfg.openUrlAfterStart && cfg.url.isNotBlank()) ui.postDelayed({ openUrl(cfg.url) }, 500)
            } else {
                Toast.makeText(this, "Screen recording was not allowed.", Toast.LENGTH_SHORT).show()
                startMonitorIfPossible()
            }
        }

    private val meterTick = object : Runnable {
        override fun run() {
            val recording = RecorderState.status != RecorderState.Status.IDLE
            val l = if (recording) RecorderState.micLeft else monitorL
            val r = if (recording) RecorderState.micRight else monitorR
            val g = if (recording) RecorderState.game else 0f
            shownL = max(Levels.toMeter(l), shownL * 0.85f)
            shownR = max(Levels.toMeter(r), shownR * 0.85f)
            shownG = max(Levels.toMeter(g), shownG * 0.85f)
            meterMic1.level = shownL
            meterMic2.level = shownR
            meterGame.level = shownG
            if (RecorderState.status == RecorderState.Status.RECORDING) {
                status.text = "● Recording " +
                    RecorderState.formatElapsed(SystemClock.elapsedRealtime() - RecorderState.recordingSinceElapsed)
            }
            ui.postDelayed(this, 60)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        cfg = Prefs.load(this)

        recordButton = findViewById(R.id.btn_record)
        overlayButton = findViewById(R.id.btn_overlay)
        status = findViewById(R.id.status)
        lastResult = findViewById(R.id.last_result)
        micDevice = findViewById(R.id.mic_device)
        labelMic2 = findViewById(R.id.label_mic2)
        meterMic1 = findViewById(R.id.meter_mic1)
        meterMic2 = findViewById(R.id.meter_mic2)
        meterGame = findViewById(R.id.meter_game)

        bindSettings()

        recordButton.setOnClickListener { onRecordClicked() }
        overlayButton.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(this, "Open Settings > Apps > DuoCap and allow floating windows.", Toast.LENGTH_LONG).show()
            }
        }

        val firstAsk = requiredPermissions().toMutableList()
        if (Build.VERSION.SDK_INT >= 33) firstAsk += Manifest.permission.POST_NOTIFICATIONS
        val missing = firstAsk.filterNot(::granted)
        if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        RecorderState.addListener(stateListener)
        audioManager.registerAudioDeviceCallback(deviceCallback, ui)
        refreshState()
        refreshMicDevice()
        startMonitorIfPossible()
        ui.post(meterTick)
    }

    override fun onPause() {
        resumed = false
        RecorderState.removeListener(stateListener)
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        stopMonitor()
        ui.removeCallbacks(meterTick)
        super.onPause()
    }

    // ---- Settings ----

    private fun bindSettings() {
        val micMode = findViewById<Spinner>(R.id.mic_mode)
        val quality = findViewById<Spinner>(R.id.screen_quality)
        val fps = findViewById<Spinner>(R.id.screen_fps)
        val gameAudio = findViewById<CompoundButton>(R.id.game_audio)
        val camera = findViewById<CompoundButton>(R.id.camera_enabled)
        val cameraRes = findViewById<Spinner>(R.id.camera_res)
        val overlayMode = findViewById<Spinner>(R.id.overlay_mode)
        val rotation = findViewById<Spinner>(R.id.camera_rotation)
        val openUrl = findViewById<CompoundButton>(R.id.open_url)
        val url = findViewById<EditText>(R.id.url)
        settingsViews = listOf(micMode, quality, fps, gameAudio, camera, cameraRes, overlayMode, rotation, openUrl, url)

        overlayMode.setup(Prefs.OVERLAY_MODE_LABELS, cfg.overlayMode.ordinal) {
            updateConfig(cfg.copy(overlayMode = OverlayMode.entries[it]))
            refreshState()
        }

        micMode.setup(Prefs.MIC_MODE_LABELS, cfg.micMode.ordinal) { updateConfig(cfg.copy(micMode = MicMode.entries[it])) }
        quality.setup(Prefs.SCREEN_SCALE_LABELS, cfg.screenScaleIndex) { updateConfig(cfg.copy(screenScaleIndex = it)) }
        fps.setup(Prefs.SCREEN_FPS_LABELS, cfg.screenFpsIndex) { updateConfig(cfg.copy(screenFpsIndex = it)) }
        cameraRes.setup(Prefs.CAMERA_HEIGHT_LABELS, cfg.cameraResIndex) { updateConfig(cfg.copy(cameraResIndex = it)) }
        rotation.setup(Prefs.CAMERA_ROTATION_LABELS, cfg.cameraRotationIndex) { updateConfig(cfg.copy(cameraRotationIndex = it)) }

        gameAudio.setOnCheckedChangeListener(null)
        camera.setOnCheckedChangeListener(null)
        openUrl.setOnCheckedChangeListener(null)
        gameAudio.isChecked = cfg.gameAudio
        camera.isChecked = cfg.camera
        openUrl.isChecked = cfg.openUrlAfterStart
        gameAudio.setOnCheckedChangeListener { _, v -> updateConfig(cfg.copy(gameAudio = v)) }
        camera.setOnCheckedChangeListener { _, v ->
            updateConfig(cfg.copy(camera = v))
            if (v && !granted(Manifest.permission.CAMERA)) permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA))
        }
        openUrl.setOnCheckedChangeListener { _, v -> updateConfig(cfg.copy(openUrlAfterStart = v)) }

        if (url.text.toString() != cfg.url) url.setText(cfg.url)
        if (!urlWatcherAdded) {
            urlWatcherAdded = true
            url.doAfterTextChanged { updateConfig(cfg.copy(url = it?.toString()?.trim().orEmpty())) }
        }
    }

    private fun updateConfig(c: RecordingConfig) {
        if (c == cfg) return
        cfg = c
        Prefs.save(this, c)
    }

    private fun Spinner.setup(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
        adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, labels)
        setSelection(selected.coerceIn(0, labels.lastIndex), false)
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = onSelect(position)
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    // ---- Recording ----

    private fun onRecordClicked() {
        when (RecorderState.status) {
            RecorderState.Status.IDLE -> {
                val missing = requiredPermissions().filterNot(::granted)
                if (missing.isNotEmpty()) {
                    pendingStart = true
                    permissionLauncher.launch(missing.toTypedArray())
                } else {
                    launchCapture()
                }
            }
            RecorderState.Status.STARTING, RecorderState.Status.RECORDING -> RecorderService.stop(this)
            RecorderState.Status.STOPPING -> Unit
        }
    }

    private fun launchCapture() {
        if (cfg.camera && !granted(Manifest.permission.CAMERA)) updateConfig(cfg.copy(camera = false))
        if (cfg.overlayMode == OverlayMode.NONE || !Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "To stop: swipe down and tap Stop on the DuoCap notification.", Toast.LENGTH_LONG).show()
        }
        stopMonitor() // free the receiver for the recording
        val mpm = getSystemService(MediaProjectionManager::class.java)
        projectionLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun openUrl(raw: String) {
        val link = if (raw.startsWith("http://") || raw.startsWith("https://")) raw else "https://$raw"
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "No browser found to open $link", Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshState() {
        val st = RecorderState.status
        recordButton.isEnabled = st != RecorderState.Status.STOPPING
        recordButton.text = when (st) {
            RecorderState.Status.IDLE -> "Start recording"
            RecorderState.Status.STARTING -> "Starting… (tap to cancel)"
            RecorderState.Status.RECORDING -> "Stop recording"
            RecorderState.Status.STOPPING -> "Saving…"
        }
        if (st != RecorderState.Status.RECORDING) {
            status.text = when (st) {
                RecorderState.Status.STARTING -> "Starting…"
                RecorderState.Status.STOPPING -> "Saving files…"
                else -> ""
            }
        }
        lastResult.text = RecorderState.lastResult?.let { "Last recording:\n$it" } ?: ""
        val needsOverlay = cfg.overlayMode != OverlayMode.NONE && !Settings.canDrawOverlays(this)
        overlayButton.visibility = if (needsOverlay) View.VISIBLE else View.GONE
        settingsViews.forEach { it.isEnabled = st == RecorderState.Status.IDLE }
        if (st == RecorderState.Status.IDLE) startMonitorIfPossible() else stopMonitor()
    }

    // ---- Mic monitor (level meters before recording) ----

    private fun onDevicesChanged() {
        refreshMicDevice()
        if (RecorderState.status == RecorderState.Status.IDLE) {
            stopMonitor()
            startMonitorIfPossible()
        }
    }

    private fun refreshMicDevice() {
        val d = UsbMics.find(audioManager)
        val channels = monitor?.channelCount ?: RecorderState.micChannels
        micDevice.text = if (d != null) {
            "Connected: ${UsbMics.name(d)}" + if (channels > 0) " ($channels-channel)" else ""
        } else {
            "No USB receiver detected: the phone's own mic will be used. Plug the DJI receiver into the USB-C port."
        }
        labelMic2.alpha = if (channels == 1) 0.4f else 1f
    }

    private fun startMonitorIfPossible() {
        if (monitor != null || isFinishing) return
        if (RecorderState.status != RecorderState.Status.IDLE) return
        if (!granted(Manifest.permission.RECORD_AUDIO)) return
        if (!resumed) return
        val m = MicSource(UsbMics.find(audioManager), null) { l, r ->
            monitorL = l
            monitorR = r
        }
        if (m.prepare()) {
            m.start(null)
            monitor = m
        }
        refreshMicDevice()
    }

    private fun stopMonitor() {
        monitor?.stop()
        monitor = null
        monitorL = 0f
        monitorR = 0f
    }

    // ---- Permissions ----

    /** Needed before recording. Notifications are asked for once in onCreate but never block. */
    private fun requiredPermissions(): List<String> = buildList {
        add(Manifest.permission.RECORD_AUDIO)
        if (cfg.camera) add(Manifest.permission.CAMERA)
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
}
