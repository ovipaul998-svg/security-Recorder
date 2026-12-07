package com.ovipaul.securityrecorder

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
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
    private var wasRecording = false
    private var pendingDownloadFile: File? = null
    private var volumeDownCount = 0
    private var volumeUpCount = 0
    private var lastDownAt = 0L
    private var lastUpAt = 0L
    private val handler = Handler(Looper.getMainLooper())
    private val refreshTask = object : Runnable {
        override fun run() {
            updateStatus()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(16))
            setBackgroundColor(Color.rgb(10, 16, 29))
        }
        val logo = TextView(this).apply {
            text = "🛡"
            textSize = 68f
            gravity = Gravity.CENTER
            setPadding(0, 12, 0, 0)
        }
        val title = TextView(this).apply { text = "SAFETY RECORDER"; textSize = 23f; gravity = Gravity.CENTER; setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD); setPadding(0, dp(4), 0, dp(8)) }
        status = TextView(this).apply { textSize = 16f; gravity = Gravity.CENTER; setTextColor(Color.rgb(145, 230, 210)); setPadding(dp(12), dp(16), dp(12), dp(16)); background = rounded(Color.rgb(21, 35, 52), 16) }
        startButton = Button(this).apply {
            text = "START RECORDING"
            textSize = 18f
            minHeight = dp(64)
            setTextColor(Color.WHITE)
            background = rounded(Color.rgb(0, 145, 130), 16)
            setOnClickListener { requestMicAndStart() }
        }
        stopButton = Button(this).apply { text = "STOP & SAVE"; textSize = 16f; setTextColor(Color.WHITE); background = rounded(Color.rgb(180, 55, 65), 14); setOnClickListener { stopRecording() } }
        val lockHelp = TextView(this).apply {
            text = "Pocket shortcut: allow microphone and notifications. Then lock your phone and tap the START RECORDING action on the lock-screen notification."
            textSize = 12f
            setTextColor(Color.rgb(170, 185, 205))
            setPadding(dp(4), dp(8), dp(4), dp(12))
        }
        val gestureHelp = TextView(this).apply {
            text = "While this app is open: press Volume Down 6 times to start, or Volume Up 6 times to stop. These volume shortcuts do not work reliably on the lock screen."
            textSize = 12f
            setTextColor(Color.rgb(170, 185, 205))
            setPadding(dp(4), dp(4), dp(4), dp(12))
        }
        val recordingsTitle = TextView(this).apply { text = "SAVED RECORDINGS"; textSize = 17f; setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD); setPadding(0, dp(16), 0, dp(8)) }
        recordingsList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(recordingsList) }
        root.addView(logo)
        root.addView(title)
        root.addView(status)
        root.addView(startButton, LinearLayout.LayoutParams(-1, -2))
        root.addView(stopButton)
        root.addView(lockHelp)
        root.addView(gestureHelp)
        root.addView(recordingsTitle)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        refreshRecordings()
        updateStatus()
        requestQuickControlPermissions()
    }

    private fun requestQuickControlPermissions() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC_SETUP_REQUEST)
            return
        }
        requestNotificationPermissionOrShowShortcut()
    }

    private fun requestNotificationPermissionOrShowShortcut() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATION_REQUEST)
        } else {
            QuickControlNotification.show(this)
        }
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
        refreshRecordings()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
            (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)) {
            QuickControlNotification.show(this)
        }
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
        val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        when (requestCode) {
            MIC_REQUEST -> if (granted) startRecordingService() else {
                status.text = "Microphone permission denied."
                Toast.makeText(this, "Allow microphone permission to record.", Toast.LENGTH_LONG).show()
            }
            MIC_SETUP_REQUEST -> if (granted) requestNotificationPermissionOrShowShortcut() else {
                Toast.makeText(this, "Microphone permission is needed for recording.", Toast.LENGTH_LONG).show()
            }
            NOTIFICATION_REQUEST -> if (granted) QuickControlNotification.show(this) else {
                Toast.makeText(this, "Allow notifications to use the lock-screen Start shortcut.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun updateStatus() {
        val recording = RecorderService.isRecording
        if (recording) {
            val elapsed = ((SystemClock.elapsedRealtime() - RecorderService.recordingStartedAtElapsedRealtime) / 1000L).coerceAtLeast(0L)
            status.text = "● RECORDING\n${formatDuration(elapsed)} elapsed\nStop to finish and save"
        } else {
            status.text = "READY\nYour recordings are saved on this device"
        }
        startButton.isEnabled = !recording
        stopButton.isEnabled = recording
        if (wasRecording && !recording) refreshRecordings()
        wasRecording = recording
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
            val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(12)); background = rounded(Color.rgb(21, 31, 48), 14) }
            val date = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()).format(Date(file.lastModified()))
            val info = TextView(this).apply {
                text = "${file.name}\n$date\nDuration: ${formatDuration(recordingDurationSeconds(file))} • ${formatSize(file.length())}"
                textSize = 13f
                setTextColor(Color.rgb(225, 233, 245))
            }
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val play = Button(this).apply { text = "PLAY"; setOnClickListener { playFile(file) } }
            val download = Button(this).apply {
                text = "DOWNLOAD"
                setOnClickListener { downloadRecording(file) }
            }
            val delete = Button(this).apply {
                text = "DELETE"
                setOnClickListener { confirmDelete(file) }
            }
            actions.addView(play, LinearLayout.LayoutParams(0, -2, 1f))
            actions.addView(download, LinearLayout.LayoutParams(0, -2, 1f))
            actions.addView(delete, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(info)
            row.addView(actions)
            recordingsList.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        }
    }

    private fun confirmDelete(file: File) {
        AlertDialog.Builder(this)
            .setTitle("Delete recording?")
            .setMessage("Are you sure you want to permanently delete ${file.name}?")
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("DELETE") { _, _ ->
                if (player != null) stopPlayback()
                if (file.delete()) {
                    Toast.makeText(this, "Recording deleted", Toast.LENGTH_SHORT).show()
                    refreshRecordings()
                } else {
                    Toast.makeText(this, "Could not delete file", Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    private fun downloadRecording(file: File) {
        try {
            pendingDownloadFile = file
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "audio/wav"
                putExtra(Intent.EXTRA_TITLE, file.name)
            }
            startActivityForResult(intent, DOWNLOAD_REQUEST)
        } catch (e: Exception) {
            pendingDownloadFile = null
            Toast.makeText(this, "Could not open file picker: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Use Activity Result APIs in a future update")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != DOWNLOAD_REQUEST) return
        val source = pendingDownloadFile
        pendingDownloadFile = null
        val destination = if (resultCode == RESULT_OK) data?.data else null
        if (source == null || destination == null) {
            Toast.makeText(this, "Download cancelled", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            contentResolver.openOutputStream(destination)?.use { output ->
                source.inputStream().use { input -> input.copyTo(output) }
            } ?: throw java.io.IOException("Unable to create destination file")
            Toast.makeText(this, "Recording downloaded successfully", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Download failed: ${e.message}", Toast.LENGTH_LONG).show()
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

    private fun recordingDurationSeconds(file: File): Long =
        (file.length() - 44L).coerceAtLeast(0L) / (44100L * 2L)

    private fun formatDuration(totalSeconds: Long): String {
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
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
        private const val MIC_SETUP_REQUEST = 1002
        private const val NOTIFICATION_REQUEST = 1003
        private const val DOWNLOAD_REQUEST = 1004
        private const val GESTURE_PRESSES = 6
        private const val GESTURE_WINDOW_MS = 2500L
    }
}
