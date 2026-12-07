package com.ovipaul.securityrecorder

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var recordingsList: LinearLayout
    private lateinit var startButton: Button
    private lateinit var stopButton: Button
    private var player: MediaPlayer? = null
    private var volumeDownCount = 0
    private var volumeUpCount = 0
    private var lastDownAt = 0L
    private var lastUpAt = 0L
    private val handler = Handler(Looper.getMainLooper())
    private val refreshTask = object : Runnable {
        override fun run() {
            updateStatus()
            // Keep polling while the screen is visible so asynchronous service
            // startup/finalization cannot leave the buttons in a stale state.
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 20)
        }
        val title = TextView(this).apply { text = "Safety Recorder"; textSize = 25f; gravity = Gravity.CENTER }
        status = TextView(this).apply { textSize = 15f; gravity = Gravity.CENTER; setPadding(0, 12, 0, 12) }
        startButton = Button(this).apply { text = "START RECORDING"; setOnClickListener { requestMicAndStart() } }
        stopButton = Button(this).apply { text = "STOP & SAVE"; setOnClickListener { stopRecording() } }
        val gestureHelp = TextView(this).apply {
            text = "Quick controls (while this app is open): press Volume Down 6 times to start, or Volume Up 6 times to stop. Keep the app visible. Android does not allow this shortcut reliably while the screen is locked."
            textSize = 13f
            setPadding(4, 8, 4, 16)
        }
        val recordingsTitle = TextView(this).apply { text = "Saved recordings"; textSize = 20f; setPadding(0, 16, 0, 8) }
        recordingsList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(recordingsList) }
        root.addView(title)
        root.addView(status)
        root.addView(startButton)
        root.addView(stopButton)
        root.addView(gestureHelp)
        root.addView(recordingsTitle)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        refreshRecordings()
        updateStatus()
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
        refreshRecordings()
        handler.removeCallbacks(refreshTask)
        handler.post(refreshTask)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refreshTask)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            val now = SystemClock.elapsedRealtime()
            when (event.keyCode) {
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    volumeDownCount = if (now - lastDownAt <= GESTURE_WINDOW_MS) volumeDownCount + 1 else 1
                    lastDownAt = now
                    volumeUpCount = 0
                    if (volumeDownCount >= GESTURE_PRESSES) {
                        volumeDownCount = 0
                        requestMicAndStart()
                    }
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    volumeUpCount = if (now - lastUpAt <= GESTURE_WINDOW_MS) volumeUpCount + 1 else 1
                    lastUpAt = now
                    volumeDownCount = 0
                    if (volumeUpCount >= GESTURE_PRESSES) {
                        volumeUpCount = 0
                        stopRecording()
                    }
                    return true
                }
            }
        }
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || event.keyCode == KeyEvent.KEYCODE_VOLUME_UP) return true
        return super.dispatchKeyEvent(event)
    }

    private fun requestMicAndStart() {
        if (RecorderService.isRecording) {
            Toast.makeText(this, "Already recording", Toast.LENGTH_SHORT).show()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC_REQUEST)
        } else startRecordingService()
    }

    private fun startRecordingService() {
        val intent = Intent(this, RecorderService::class.java).setAction(RecorderService.ACTION_START)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
            status.text = "Starting recorder…"
            handler.post(refreshTask)
        } catch (e: Exception) {
            Toast.makeText(this, "Could not start: ${e.message}", Toast.LENGTH_LONG).show()
            updateStatus()
        }
    }

    private fun stopRecording() {
        // Always send STOP: the UI's cached state can lag behind the service.
        // The service safely handles STOP even if startup has not completed.
        try {
            startService(Intent(this, RecorderService::class.java).setAction(RecorderService.ACTION_STOP))
            status.text = "Stop requested — finishing and saving the WAV file…"
            startButton.isEnabled = false
            stopButton.isEnabled = false
            handler.post(refreshTask)
            handler.postDelayed({ updateStatus(); refreshRecordings() }, 1200)
        } catch (e: Exception) {
            Toast.makeText(this, "Could not send stop command: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == MIC_REQUEST) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startRecordingService()
            else {
                status.text = "Microphone permission denied."
                Toast.makeText(this, "Allow microphone permission to record.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun updateStatus() {
        val recording = RecorderService.isRecording
        status.text = if (recording) "● RECORDING — stop to finish and save the WAV file." else "Ready. Your saved recordings appear below."
        startButton.isEnabled = !recording
        // Keep STOP available even if the activity's process state is briefly stale.
        stopButton.isEnabled = true
        if (!recording) refreshRecordings()
    }

    private fun recordingsDirectory(): File = File(getExternalFilesDir(Environment.DIRECTORY_MUSIC), "SafetyRecorder")

    private fun refreshRecordings() {
        if (!::recordingsList.isInitialized) return
        recordingsList.removeAllViews()
        val files = recordingsDirectory().listFiles { f -> f.isFile && f.extension.equals("wav", true) }
            ?.sortedByDescending { it.lastModified() }.orEmpty()
        if (files.isEmpty()) {
            recordingsList.addView(TextView(this).apply {
                text = "No saved recordings yet. Start recording, then press STOP & SAVE."
                textSize = 14f
                setPadding(4, 12, 4, 12)
            })
            return
        }
        files.forEach { file ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(8, 10, 8, 10) }
            val date = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()).format(Date(file.lastModified()))
            val info = TextView(this).apply {
                text = "${file.name}\n$date • ${formatSize(file.length())}"
                textSize = 14f
            }
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val play = Button(this).apply { text = "PLAY"; setOnClickListener { playFile(file) } }
            val delete = Button(this).apply {
                text = "DELETE"
                setOnClickListener {
                    stopPlayback()
                    if (file.delete()) {
                        Toast.makeText(this@MainActivity, "Recording deleted", Toast.LENGTH_SHORT).show()
                        refreshRecordings()
                    } else Toast.makeText(this@MainActivity, "Could not delete file", Toast.LENGTH_SHORT).show()
                }
            }
            actions.addView(play, LinearLayout.LayoutParams(0, -2, 1f))
            actions.addView(delete, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(info)
            row.addView(actions)
            recordingsList.addView(row)
        }
    }

    private fun playFile(file: File) {
        stopPlayback()
        try {
            player = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener { stopPlayback() }
                prepare()
                start()
            }
            Toast.makeText(this, "Playing ${file.name}", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            stopPlayback()
            Toast.makeText(this, "Cannot play recording: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun stopPlayback() {
        try { player?.stop() } catch (_: Exception) {}
        try { player?.release() } catch (_: Exception) {}
        player = null
    }

    private fun formatSize(bytes: Long): String =
        if (bytes < 1024L * 1024L) "${bytes / 1024L} KB" else String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        stopPlayback()
        super.onDestroy()
    }

    companion object {
        private const val MIC_REQUEST = 1001
        private const val GESTURE_PRESSES = 6
        private const val GESTURE_WINDOW_MS = 2500L
    }
}
