package com.ovipaul.securityrecorder

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var startButton: Button
    private lateinit var stopButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(32, 40, 32, 40) }
        status = TextView(this).apply { textSize = 18f; gravity = Gravity.CENTER }
        startButton = Button(this).apply { text = "START RECORDING"; setOnClickListener { requestMicAndStart() } }
        stopButton = Button(this).apply { text = "STOP RECORDING"; isEnabled = false; setOnClickListener { stopRecording() } }
        layout.addView(status); layout.addView(startButton); layout.addView(stopButton)
        setContentView(layout)
        updateUi()
    }

    private fun requestMicAndStart() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC_REQUEST)
        } else startRecordingService()
    }

    private fun startRecordingService() {
        val intent = Intent(this, RecorderService::class.java).setAction(RecorderService.ACTION_START)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
            status.text = "Recording starting. The ongoing notification will remain visible."
            startButton.isEnabled = false; stopButton.isEnabled = true
        } catch (e: Exception) {
            Toast.makeText(this, "Could not start: " + e.message, Toast.LENGTH_LONG).show(); updateUi()
        }
    }

    private fun stopRecording() {
        startService(Intent(this, RecorderService::class.java).setAction(RecorderService.ACTION_STOP))
        status.text = "Stopping and saving WAV…"; stopButton.isEnabled = false
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == MIC_REQUEST) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startRecordingService()
            else { status.text = "Microphone permission denied. Recording is unavailable."; updateUi() }
        }
    }

    private fun updateUi() {
        val granted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        status.text = if (granted) "Microphone permission granted. Ready." else "Microphone permission is required."
        startButton.isEnabled = true; stopButton.isEnabled = false
    }
    companion object { private const val MIC_REQUEST = 1001 }
}
