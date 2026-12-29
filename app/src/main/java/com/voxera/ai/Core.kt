package com.voxera.ai

import android.annotation.SuppressLint
import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.media.*
import android.os.*
import androidx.compose.runtime.*
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

object Native {
    init { System.loadLibrary("voxera") }
    external fun create(): Long
    external fun destroy(h: Long)
    external fun process(h: Long, pcm: ShortArray, params: FloatArray)
    external fun mp3(wav: String, mp3: String, kbps: Int): Boolean
}

object Rec {
    var active by mutableStateOf(false)
    @Volatile var paused = false
    var pausedUi by mutableStateOf(false)
    var samples by mutableStateOf(0L)
    var levels by mutableStateOf(List(60) { 0f })
    var clipped by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var saved by mutableStateOf(0)
    @Volatile var params = FloatArray(13)
    fun pause(p: Boolean) { paused = p; pausedUi = p }
}

fun dir(c: Context) = File(c.filesDir, "rec").apply { mkdirs() }

private fun header(bytes: Int): ByteArray = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    .put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray()).putInt(16)
    .putShort(1).putShort(1).putInt(48000).putInt(96000).putShort(2).putShort(16)
    .put("data".toByteArray()).putInt(bytes).array()

class RecorderService : Service() {
    @Volatile private var running = false
    private var thread: Thread? = null

    override fun onBind(i: Intent?) = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (running) return START_NOT_STICKY
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("rec", "Kayıt", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "rec").setContentTitle("VOXERA AI").setContentText("Kayıt oturumu açık")
            .setSmallIcon(R.drawable.ic_mic).setContentIntent(open).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 30) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(1, n)
        running = true
        Rec.active = true; Rec.pause(false); Rec.samples = 0; Rec.clipped = false; Rec.error = null
        thread = Thread { record() }.also { it.start() }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission", "WakelockTimeout")
    private fun record() {
        val wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "voxera:rec")
        wake.acquire()
        val dsp = Native.create()
        var mic: AudioRecord? = null
        var out: RandomAccessFile? = null
        var total = 0
        val file = File(dir(this), "Kayit_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date()) + ".wav")
        try {
            val min = AudioRecord.getMinBufferSize(48000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val m = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 48000,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 4, 16384))
            mic = m
            check(m.state == AudioRecord.STATE_INITIALIZED) { "Mikrofon açılamadı" }
            out = RandomAccessFile(file, "rw").apply { write(header(0)) }
            m.startRecording()
            val pcm = ShortArray(512)
            val bytes = ByteBuffer.allocate(1024).order(ByteOrder.LITTLE_ENDIAN)
            fun write() {
                Native.process(dsp, pcm, Rec.params)
                bytes.clear(); bytes.asShortBuffer().put(pcm)
                out.write(bytes.array()); total += 1024
            }
            while (running) {
                var got = 0
                while (got < 512 && running) {
                    val r = m.read(pcm, got, 512 - got)
                    check(r >= 0) { "Mikrofon okuma hatası" }
                    got += r
                }
                if (got < 512 || Rec.paused) continue
                if (pcm.any { it > 32500 || it < -32500 }) Rec.clipped = true
                write()
                Rec.samples = total / 2L
                val peak = pcm.maxOf { kotlin.math.abs(it.toInt()) } / 32768f
                Rec.levels = Rec.levels.drop(1) + peak
            }
            pcm.fill(0); write() // flush DSP delay
        } catch (e: Exception) {
            Rec.error = e.message
        } finally {
            runCatching { mic?.stop() }; mic?.release()
            out?.let { it.seek(0); it.write(header(total)); it.close() }
            if (total == 0) file.delete()
            Native.destroy(dsp)
            wake.release()
            running = false
            Rec.active = false; Rec.pause(false); Rec.levels = List(60) { 0f }; Rec.saved++
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
        }
    }

    override fun onDestroy() { running = false; thread?.join(1500) }

    companion object {
        fun start(c: Context) = c.startForegroundService(Intent(c, RecorderService::class.java))
        fun stop(c: Context) { c.stopService(Intent(c, RecorderService::class.java)) }
    }
}
