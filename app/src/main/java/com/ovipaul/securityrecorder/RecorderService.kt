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
    @Volatile private var worker: Thread? = null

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
        getSystemService(NotificationManager::class.java).cancel(QuickControlNotification.NOTIFICATION_ID)
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else startForeground(NOTIFICATION_ID, notification)

        val rate = 44100
        val minBuffer = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) {
            failStart("Audio input is not supported on this device.")
            return
        }

        var audio: AudioRecord? = null
        var file: RandomAccessFile? = null
        var target: File? = null
        try {
            audio = createRecorder(MediaRecorder.AudioSource.UNPROCESSED, rate, minBuffer)
                ?: createRecorder(MediaRecorder.AudioSource.MIC, rate, minBuffer)
            if (audio == null) {
                failStart("Could not initialize the microphone.")
                return
            }

            val directory = File(getExternalFilesDir(Environment.DIRECTORY_MUSIC), "SafetyRecorder")
            if (!directory.exists() && !directory.mkdirs()) {
                throw IllegalStateException("Could not create the recordings folder.")
            }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
            target = File(directory, "SafetyRecording_$stamp.wav")
            file = RandomAccessFile(target, "rw")
            file.setLength(0)
            writeWavHeader(file, 0L, rate)

            audio.startRecording()
            if (audio.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IllegalStateException("Microphone did not start.")
            }

            recorder = audio
            running.set(true)
            recordingStartedAtElapsedRealtime = android.os.SystemClock.elapsedRealtime()
            isRecording = true
            val activeRecorder = audio
            val activeFile = file
            worker = Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                val buffer = ByteArray(maxOf(minBuffer, 4096))
                var totalBytes = 0L
                var smoothedGain = 1.0f
                try {
                    while (running.get()) {
                        val count = activeRecorder.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                        if (count > 0) {
                            // Adaptively lift quieter speech while avoiding excessive gain
                            // on already-loud sounds. This cannot recover sound the mic misses.
                            smoothedGain = applyAdaptiveGain(buffer, count, smoothedGain)
                            activeFile.write(buffer, 0, count)
                            totalBytes += count
                        } else if (count < 0) {
                            break
                        }
                    }
                } catch (_: Exception) {
                    // Preserve and finalize all samples already captured.
                } finally {
                    try {
                        activeFile.seek(0)
                        writeWavHeader(activeFile, totalBytes, rate)
                        activeFile.fd.sync()
                    } catch (_: Exception) {
                    } finally {
                        try { activeFile.close() } catch (_: Exception) {}
                        try { activeRecorder.release() } catch (_: Exception) {}
                        recorder = null
                        worker = null
                        running.set(false)
                        isRecording = false
                        recordingStartedAtElapsedRealtime = 0L
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }, "SafetyRecorderAudio").apply { start() }
            file = null
            audio = null
        } catch (e: SecurityException) {
            try { file?.close() } catch (_: Exception) {}
            try { audio?.release() } catch (_: Exception) {}
            target?.delete()
            failStart("Microphone permission is missing. Allow it and try again.")
        } catch (e: Exception) {
            try { file?.close() } catch (_: Exception) {}
            try { audio?.release() } catch (_: Exception) {}
            target?.delete()
            failStart("Could not start recording: ${e.message ?: "audio error"}")
        }
    }


    private fun applyAdaptiveGain(buffer: ByteArray, length: Int, previousGain: Float): Float {
        var i = 0
        var sampleCount = 0
        var sumSquares = 0.0
        while (i + 1 < length) {
            val low = buffer[i].toInt() and 0xff
            val high = buffer[i + 1].toInt()
            val sample = ((high shl 8) or low).toShort().toInt()
            sumSquares += sample.toDouble() * sample.toDouble()
            sampleCount++
            i += 2
        }
        if (sampleCount == 0) return previousGain

        val rms = kotlin.math.sqrt(sumSquares / sampleCount).toFloat()
        val desiredGain = if (rms < 1.0f) 1.0f else (TARGET_RMS / rms).coerceIn(1.0f, MAX_ADAPTIVE_GAIN)
        // Smooth changes between audio blocks to reduce audible volume pumping.
        val gain = previousGain + (desiredGain - previousGain) * GAIN_SMOOTHING

        i = 0
        while (i + 1 < length) {
            val low = buffer[i].toInt() and 0xff
            val high = buffer[i + 1].toInt()
            val sample = ((high shl 8) or low).toShort().toInt()
            val amplified = (sample * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            buffer[i] = (amplified and 0xff).toByte()
            buffer[i + 1] = ((amplified shr 8) and 0xff).toByte()
            i += 2
        }
        return gain
    }

    private fun createRecorder(source: Int, rate: Int, minBuffer: Int): AudioRecord? {
        return try {
            val candidate = AudioRecord(
                source, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, minBuffer * 2
            )
            if (candidate.state == AudioRecord.STATE_INITIALIZED) candidate else {
                candidate.release()
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun stopRecording() {
        if (!running.get()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        running.set(false)
        try {
            recorder?.stop() // Unblocks the audio thread. That thread alone finalizes and closes the file.
        } catch (_: Exception) {
            // Worker finally block still closes the WAV safely.
        }
    }

    private fun failStart(message: String) {
        running.set(false)
        isRecording = false
        recordingStartedAtElapsedRealtime = 0L
        getSystemService(NotificationManager::class.java).notify(ERROR_NOTIFICATION_ID, buildErrorNotification(message))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Recording", NotificationManager.IMPORTANCE_LOW))
            manager.createNotificationChannel(NotificationChannel(ERROR_CHANNEL_ID, "Recorder messages", NotificationManager.IMPORTANCE_DEFAULT))
        }
    }

    private fun buildNotification(): Notification {
        val stop = PendingIntent.getService(
            this, 1, Intent(this, RecorderService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val open = PendingIntent.getActivity(
            this, 2, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID) else Notification.Builder(this)
        return builder.setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Safety Recorder is recording")
            .setContentText("Microphone active • Stop to finalize and save WAV")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_media_pause, "Stop & save", stop).build())
            .build()
    }

    private fun buildErrorNotification(message: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, ERROR_CHANNEL_ID) else Notification.Builder(this)
        return builder.setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("Safety Recorder")
            .setContentText(message)
            .setAutoCancel(true)
            .build()
    }

    private fun writeWavHeader(file: RandomAccessFile, dataBytes: Long, sampleRate: Int) {
        file.writeBytes("RIFF")
        writeIntLE(file, (36L + dataBytes).toInt())
        file.writeBytes("WAVEfmt ")
        writeIntLE(file, 16)
        writeShortLE(file, 1)
        writeShortLE(file, 1)
        writeIntLE(file, sampleRate)
        writeIntLE(file, sampleRate * 2)
        writeShortLE(file, 2)
        writeShortLE(file, 16)
        file.writeBytes("data")
        writeIntLE(file, dataBytes.toInt())
    }

    private fun writeIntLE(file: RandomAccessFile, value: Int) {
        file.write(value and 255)
        file.write((value shr 8) and 255)
        file.write((value shr 16) and 255)
        file.write((value shr 24) and 255)
    }

    private fun writeShortLE(file: RandomAccessFile, value: Int) {
        file.write(value and 255)
        file.write((value shr 8) and 255)
    }

    override fun onDestroy() {
        running.set(false)
        isRecording = false
        try { recorder?.stop() } catch (_: Exception) {}
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.ovipaul.securityrecorder.START"
        const val ACTION_STOP = "com.ovipaul.securityrecorder.STOP"
        @Volatile var isRecording: Boolean = false
            private set
        @Volatile var recordingStartedAtElapsedRealtime: Long = 0L
            private set
        private const val CHANNEL_ID = "safety_recording"
        private const val ERROR_CHANNEL_ID = "safety_recorder_messages"
        private const val NOTIFICATION_ID = 7101
        private const val ERROR_NOTIFICATION_ID = 7102
        private const val TARGET_RMS = 5000.0f
        private const val MAX_ADAPTIVE_GAIN = 10.0f // 20 dB maximum digital gain (10x amplitude)
        private const val GAIN_SMOOTHING = 0.25f
    }
}
