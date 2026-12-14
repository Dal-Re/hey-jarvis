package it.dal.heyjarvis

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log

class WakeWordService : Service() {

    companion object {
        private const val TAG = "HeyJarvis"
        const val ACTION_STOP = "it.dal.heyjarvis.STOP"
        const val ACTION_RESUME = "it.dal.heyjarvis.RESUME"
        private const val CHANNEL_LISTEN = "listen"
        private const val CHANNEL_ALERT = "alert"
        private const val NOTIF_ID = 1
        private const val ALERT_ID = 2
        private const val SAMPLE_RATE = 16000

        @Volatile var running = false
            private set
        @Volatile var lastScore = 0f
        @Volatile var lastError: String? = null

        fun start(context: Context) {
            val i = Intent(context, WakeWordService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, WakeWordService::class.java).setAction(ACTION_STOP))
        }
    }

    @Volatile private var loopActive = false
    @Volatile private var pausedUntil = 0L
    private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                shutdown()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RESUME -> {
                pausedUntil = 0L
                updateNotification(listening = true)
                return START_STICKY
            }
        }
        createChannels()
        val notif = buildNotification(listening = true)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
        if (!loopActive) startLoop()
        return START_STICKY
    }

    private fun startLoop() {
        loopActive = true
        running = true
        lastError = null
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HeyJarvis:listen").apply {
            setReferenceCounted(false)
            acquire()
        }
        worker = Thread({ listenLoop() }, "wakeword").apply { start() }
    }

    @SuppressLint("MissingPermission")
    private fun newRecorder(): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val size = maxOf(minBuf, WakeWordDetector.CHUNK * 2 * 4)
        return try {
            val r = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size
            )
            if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); null } else r
        } catch (e: Exception) {
            Log.e(TAG, "AudioRecord", e); null
        }
    }

    private fun listenLoop() {
        val detector = try {
            WakeWordDetector(this)
        } catch (e: Exception) {
            Log.e(TAG, "Modelli non caricati", e)
            lastError = "Modelli non caricati: ${e.message}"
            loopActive = false
            running = false
            return
        }
        val chunk = ShortArray(WakeWordDetector.CHUNK)
        var recorder: AudioRecord? = null
        var cooldownUntil = 0L

        try {
            while (loopActive) {
                // In pausa dopo un'attivazione: microfono libero per Claude
                if (SystemClock.elapsedRealtime() < pausedUntil) {
                    recorder?.let { it.stop(); it.release() }
                    recorder = null
                    Thread.sleep(250)
                    continue
                }
                if (recorder == null) {
                    recorder = newRecorder()
                    if (recorder == null) {
                        lastError = "Microfono non disponibile"
                        Thread.sleep(1000); continue
                    }
                    lastError = null
                    detector.reset()
                    recorder.startRecording()
                    updateNotification(listening = true)
                }

                var read = 0
                while (read < chunk.size && loopActive) {
                    val n = recorder.read(chunk, read, chunk.size - read)
                    if (n <= 0) break
                    read += n
                }
                if (read < chunk.size) {
                    // il sistema ci ha tolto il microfono: ricrea
                    recorder.release(); recorder = null
                    Thread.sleep(500); continue
                }

                val score = detector.process(chunk)
                lastScore = score
                val now = SystemClock.elapsedRealtime()
                if (score >= Prefs.threshold(this) && now > cooldownUntil) {
                    Log.i(TAG, "Hey Jarvis rilevato ($score)")
                    cooldownUntil = now + 2000
                    pausedUntil = now + Prefs.pauseSeconds(this) * 1000L
                    recorder.stop(); recorder.release(); recorder = null
                    onWakeWord()
                }
            }
        } catch (e: InterruptedException) {
            // uscita
        } catch (e: Exception) {
            Log.e(TAG, "Errore ascolto", e)
            lastError = e.message
        } finally {
            recorder?.let { try { it.stop() } catch (_: Exception) {}; it.release() }
            detector.close()
            running = false
        }
    }

    private fun onWakeWord() {
        vibrate()
        updateNotification(listening = false)
        val ok = ClaudeLauncher.launch(this)
        if (!ok) showTapToOpen()
    }

    private fun vibrate() {
        try {
            @Suppress("DEPRECATION")
            val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            v.vibrate(VibrationEffect.createOneShot(120, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {}
    }

    private fun showTapToOpen() {
        val intent = ClaudeLauncher.intent(this) ?: return
        val pi = PendingIntent.getActivity(
            this, 10, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = Notification.Builder(this, CHANNEL_ALERT)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Sì, Dal?")
            .setContentText("Tocca per aprire Claude")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_CALL)
            .build()
        getSystemService(NotificationManager::class.java).notify(ALERT_ID, n)
    }

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_LISTEN, "Ascolto Hey Jarvis", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERT, "Attivazione Jarvis", NotificationManager.IMPORTANCE_HIGH)
        )
    }

    private fun buildNotification(listening: Boolean): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stopPi = PendingIntent.getService(
            this, 1, Intent(this, WakeWordService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val b = Notification.Builder(this, CHANNEL_LISTEN)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(if (listening) "Jarvis in ascolto" else "Jarvis in pausa")
            .setContentText(
                if (listening) "Di' \"Hey Jarvis\" per aprire Claude"
                else "Microfono lasciato a Claude, riprendo tra poco"
            )
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Ferma", stopPi).build())
        if (!listening) {
            val resumePi = PendingIntent.getService(
                this, 2, Intent(this, WakeWordService::class.java).setAction(ACTION_RESUME),
                PendingIntent.FLAG_IMMUTABLE
            )
            b.addAction(Notification.Action.Builder(null, "Riprendi ora", resumePi).build())
        }
        return b.build()
    }

    private fun updateNotification(listening: Boolean) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(listening))
    }

    private fun shutdown() {
        loopActive = false
        worker?.interrupt()
        worker = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        running = false
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        shutdown()
        super.onDestroy()
    }
}
