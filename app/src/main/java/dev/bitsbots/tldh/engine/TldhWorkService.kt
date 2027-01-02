package dev.bitsbots.tldh.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.bitsbots.tldh.MainActivity
import dev.bitsbots.tldh.R
import dev.bitsbots.tldh.ui.TldhUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/**
 * Keeps tl;dh alive while a voice note is transcribed or a model/update downloads, so the work
 * continues when the user switches apps, rotates the phone or turns the display off. It shows a
 * silent progress notification (Android defers it for short jobs) and holds a partial wake lock, except
 * while the work waits for the phone to cool down; it never keeps the display on. It stops itself as soon as
 * nothing is running.
 */
class TldhWorkService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observer: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var foregroundAsTranscription: Boolean? = null
    private var inForeground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        WorkNotifications.ensureChannels(this)
        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:work")
            .apply {
                setReferenceCounted(false)
                acquire(MAX_WAKE_LOCK_MS)
            }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val engine = TldhEngine.get(this)
        if (intent?.action == ACTION_CANCEL) {
            val voiceNote = intent.getBooleanExtra(EXTRA_VOICE_NOTE, true)
            // In a new process this first waits for the job of the earlier run; the service stays
            // until that job is ended.
            scope.launch {
                engine.cancelWork(voiceNote)
                follow(engine)
            }
        } else {
            follow(engine)
        }
        return START_NOT_STICKY
    }

    /** Shows the running work until nothing runs any more; stops at once if nothing does. */
    private fun follow(engine: TldhEngine) {
        val status = engine.currentWork()
        if (status == null) {
            stop()
            return
        }
        keepAwake(status)
        goForeground(status)
        if (observer == null) {
            scope.launch { engine.work.filterNotNull().collect { keepAwake(it) } }
            observer = scope.launch {
                engine.work.conflate().collect { next ->
                    if (next == null) {
                        // A finished model download can hand over straight to the waiting voice
                        // note; don't drop the service in that gap.
                        delay(HANDOVER_GRACE_MS)
                        if (engine.currentWork() == null) stop()
                    } else {
                        show(next)
                        delay(NOTIFY_INTERVAL_MS)
                    }
                }
            }
        }
    }

    /** Android 15+: the system ends long foreground work after its daily budget. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stop()
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        super.onDestroy()
    }

    /** Holds the wake lock while something works. A phone that is to cool down may sleep, it cools faster then. */
    private fun keepAwake(status: WorkStatus) {
        val lock = wakeLock ?: return
        if (status.waiting && lock.isHeld) lock.release()
        if (!status.waiting && !lock.isHeld) lock.acquire(MAX_WAKE_LOCK_MS)
    }

    private fun show(status: WorkStatus) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM && inForeground && foregroundAsTranscription != status.transcribing) {
            goForeground(status)
        } else {
            getSystemService(NotificationManager::class.java).notify(WorkNotifications.ID_WORK, WorkNotifications.work(this, status))
        }
    }

    /**
     * Promotes the service to the foreground. The type goes straight to the platform:
     * ServiceCompat drops types newer than Android 14 (mediaProcessing), which Android 15 then
     * rejects as "type none" and kills the app. If Android refuses the foreground service for any
     * reason, the work still runs (as a plain started service) instead of crashing tl;dh.
     */
    private fun goForeground(status: WorkStatus) {
        val notification = WorkNotifications.work(this, status)
        try {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM && status.transcribing) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            }
            startForeground(WorkNotifications.ID_WORK, notification, type)
            inForeground = true
            foregroundAsTranscription = status.transcribing
        } catch (refused: RuntimeException) {
            Log.w(TAG, "Foreground service refused; work continues without it", refused)
        }
    }

    private fun stop() {
        if (inForeground) ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        inForeground = false
        // Without a foreground service the progress notification is a normal one; remove it too.
        getSystemService(NotificationManager::class.java).cancel(WorkNotifications.ID_WORK)
        stopSelf()
    }

    companion object {
        const val ACTION_CANCEL = "dev.bitsbots.tldh.action.CANCEL_WORK"

        /** Whether the notification with "Abbrechen" was about a voice note (false: a download). */
        const val EXTRA_VOICE_NOTE = "dev.bitsbots.tldh.extra.VOICE_NOTE"
        private const val TAG = "TldhWorkService"
        private const val MAX_WAKE_LOCK_MS = 60L * 60L * 1000L
        private const val NOTIFY_INTERVAL_MS = 500L
        private const val HANDOVER_GRACE_MS = 400L
    }
}

/** Notification channels and builders. Content of the voice note never goes into a notification. */
object WorkNotifications {
    private const val CHANNEL_WORK = "tldh_work"
    private const val CHANNEL_DONE = "tldh_done"
    const val ID_WORK = 1001
    private const val ID_DONE = 1002

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_WORK, "Laufende Verarbeitung", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Fortschritt, während tl;dh im Hintergrund transkribiert oder lädt."
                setShowBadge(false)
            }
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_DONE, "Zusammenfassung fertig", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Meldung, wenn eine Sprachnachricht fertig zusammengefasst ist und du gerade nicht in tl;dh bist."
            }
        )
    }

    fun work(context: Context, status: WorkStatus): Notification =
        NotificationCompat.Builder(context, CHANNEL_WORK)
            .setSmallIcon(R.drawable.ic_stat_tldh)
            .setColor(ContextCompat.getColor(context, R.color.tldh_accent))
            .setContentTitle(status.title)
            .setContentText(status.text)
            .setProgress(100, status.progress ?: 0, status.progress == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openApp(context))
            .addAction(0, "Abbrechen", cancel(context, voiceNote = status.transcribing))
            .build()

    /** Posted only while the user is outside the app; carries no content of the voice note. */
    fun notifyFinished(context: Context, outcome: TldhUiState) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        ensureChannels(context)
        val (title, text) = when (outcome) {
            is TldhUiState.Result ->
                if (outcome.checked == null) {
                    "Zusammenfassung fertig" to "Antippen, um die Sprachnachricht zu lesen."
                } else {
                    "Genau geprüft und fertig" to "Antippen, um die genaue Fassung zu lesen."
                }
            TldhUiState.NeedsModel -> "Sprachnachricht wartet" to "Antippen, um die Erkennung einzurichten."
            // The reason is tl;dh's own text and says nothing about the voice note.
            is TldhUiState.Interrupted -> outcome.problem.headline to "Deine Sprachnachricht wartet. Antippen für Details."
            else -> "Das hat nicht geklappt" to "Antippen für Details."
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_stat_tldh)
            .setColor(ContextCompat.getColor(context, R.color.tldh_accent))
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(openApp(context))
            .build()
        manager.notify(ID_DONE, notification)
    }

    fun cancelFinished(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(ID_DONE)
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun cancel(context: Context, voiceNote: Boolean): PendingIntent = PendingIntent.getService(
        context,
        1,
        Intent(context, TldhWorkService::class.java)
            .setAction(TldhWorkService.ACTION_CANCEL)
            .putExtra(TldhWorkService.EXTRA_VOICE_NOTE, voiceNote),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
}
