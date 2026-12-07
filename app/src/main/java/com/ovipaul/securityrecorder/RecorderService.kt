package com.ovipaul.securityrecorder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.Process
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class RecorderService : Service() {
    private val running = AtomicBoolean(false)
    @Volatile private var recorder: AudioRecord? = null
    private var worker: Thread? = null
    @Volatile private var output: RandomAccessFile? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopRecording()
            ACTION_START, null -> if (!running.get()) beginRecording()
        }
        return START_NOT_STICKY
    }

    private fun beginRecording() {
        createNotificationChannel()
        val note = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(NOTIFICATION_ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(NOTIFICATION_ID, note)

        val rate = 44100
        val minBuffer = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return }
        try {
            var audio = AudioRecord(MediaRecorder.AudioSource.UNPROCESSED, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuffer * 2)
            if (audio.state != AudioRecord.STATE_INITIALIZED) {
                audio.release()
                audio = AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuffer * 2)
            }
            if (audio.state != AudioRecord.STATE_INITIALIZED) { audio.release(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return }
            recorder = audio
            val dir = File(getExternalFilesDir(Environment.DIRECTORY_MUSIC), "SafetyRecorder")
            if (!dir.exists()) dir.mkdirs()
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val file = File(dir, "SafetyRecording_" + stamp + ".wav")
            val raf = RandomAccessFile(file, "rw")
            output = raf
            writeWavHeader(raf, 0L, rate)
            audio.startRecording()
            running.set(true)
            worker = Thread {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                val buffer = ByteArray(minBuffer)
                try {
                    while (running.get()) {
                        val n = audio.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                        if (n > 0) output?.write(buffer, 0, n)
                    }
                } catch (_: Exception) {
                } finally {
                    finalizeWav()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }.apply { name = "SafetyRecorderAudio"; start() }
        } catch (_: SecurityException) {
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
        } catch (_: Exception) {
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
        }
    }

    private fun stopRecording() {
        running.set(false)
        try { recorder?.stop() } catch (_: Exception) {}
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
        if (worker == null) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
    }

    private fun finalizeWav() {
        try {
            val f = output ?: return
            val bytes = (f.length() - 44L).coerceAtLeast(0L)
            f.seek(0); writeWavHeader(f, bytes, 44100); f.fd.sync(); f.close()
        } catch (_: Exception) {
        } finally { output = null; recorder = null }
    }

    private fun writeWavHeader(f: RandomAccessFile, dataBytes: Long, rate: Int) {
        f.writeBytes("RIFF"); writeIntLE(f, (36L + dataBytes).toInt()); f.writeBytes("WAVEfmt ")
        writeIntLE(f, 16); writeShortLE(f, 1); writeShortLE(f, 1); writeIntLE(f, rate)
        writeIntLE(f, rate * 2); writeShortLE(f, 2); writeShortLE(f, 16)
        f.writeBytes("data"); writeIntLE(f, dataBytes.toInt())
    }
    private fun writeIntLE(f: RandomAccessFile, v: Int) { f.write(v and 255); f.write((v shr 8) and 255); f.write((v shr 16) and 255); f.write((v shr 24) and 255) }
    private fun writeShortLE(f: RandomAccessFile, v: Int) { f.write(v and 255); f.write((v shr 8) and 255) }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Recording", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun buildNotification(): Notification {
        val stop = PendingIntent.getService(this, 1, Intent(this, RecorderService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID) else Notification.Builder(this)
        return builder.setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Safety Recorder is recording")
            .setContentText("Microphone active • WAV is being saved")
            .setOngoing(true).setContentIntent(open)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_media_pause, "Stop & save", stop).build())
            .build()
    }

    override fun onDestroy() {
        running.set(false)
        try { recorder?.stop() } catch (_: Exception) {}
        try { recorder?.release() } catch (_: Exception) {}
        try { output?.close() } catch (_: Exception) {}
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.ovipaul.securityrecorder.START"
        const val ACTION_STOP = "com.ovipaul.securityrecorder.STOP"
        private const val CHANNEL_ID = "safety_recording"
        private const val NOTIFICATION_ID = 7101
    }
}
