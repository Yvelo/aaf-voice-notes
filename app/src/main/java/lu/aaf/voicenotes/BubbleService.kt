package lu.aaf.voicenotes

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.io.File
import kotlin.math.abs

/**
 * Foreground service (type microphone) that owns the floating bubble, the recorder and the
 * upload pipeline. Started from the app while it is visible, so microphone access stays
 * allowed when the user later taps the bubble over other apps.
 */
class BubbleService : Service(), TranscriptionPipeline.Listener {

    private lateinit var prefs: Prefs
    private lateinit var wm: WindowManager
    private var bubble: BubbleView? = null
    private var params: WindowManager.LayoutParams? = null
    private var recorder: SegmentRecorder? = null
    private lateinit var pipeline: TranscriptionPipeline
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wakeLock: PowerManager.WakeLock? = null
    private var session: File? = null
    private var status: String? = null
    private var pending = 0
    private var autoOpenFor: File? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        createChannel()
        val type = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, buildNotification(), type)
            else startForeground(NOTIF_ID, buildNotification())
        } catch (e: Exception) {
            // Android refuses a microphone service started from the background: open the app instead.
            stopSelf(); return
        }
        pipeline = TranscriptionPipeline(this, scope, this)
        pipeline.start() // also resumes segments left over from a previous run
        if (prefs.showBubble) showBubble()
        running = true
        RecState.set { it.copy(serviceRunning = true, bubbleShown = bubble != null) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!::pipeline.isInitialized) return START_NOT_STICKY
        when (intent?.action) {
            ACTION_TOGGLE -> toggle()
            ACTION_START -> if (recorder?.isRunning != true) startRecording()
            ACTION_STOP -> stopRecording()
            ACTION_SHOW_BUBBLE -> { prefs.showBubble = true; showBubble(); RecState.set { it.copy(bubbleShown = bubble != null) } }
            ACTION_HIDE_BUBBLE -> { prefs.showBubble = false; hideBubble() }
            ACTION_OPEN_DOC -> openDoc()
            ACTION_CLOSE -> { stopRecording(); stopSelf() }
            ACTION_KICK -> pipeline.kick()
        }
        return START_NOT_STICKY // must be (re)started from the app for microphone access
    }

    // The app was swiped away from the recent apps: stop the recording, the bubble and the service.
    // Switching to another app does not call this: the recording keeps running in the background.
    override fun onTaskRemoved(rootIntent: Intent?) {
        stopRecording()
        hideBubble()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        running = false
        stopRecording()
        hideBubble()
        RecState.set { it.copy(serviceRunning = false, recording = false, level = 0f) }
        // Let the pipeline finish what is in flight; anything left stays on disk for next time.
        scope.cancel()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- recording

    private fun toggle() = if (recorder?.isRunning == true) stopRecording() else startRecording()

    private fun startRecording() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            toast("Autorise le micro dans l'app"); openApp(); return
        }
        if (!prefs.isConfigured()) { toast("Termine les réglages (compte Google, clé OpenRouter)"); openApp(); return }
        val dir = pipeline.newSession(prefs)
        session = dir
        pipeline.activeSession = dir
        autoOpenFor = if (prefs.autoOpenDoc) dir else null
        recorder = SegmentRecorder(
            outDir = dir,
            targetSeconds = prefs.segmentSeconds,
            smartCut = prefs.smartCut,
            onSegment = { pipeline.kick() },
            onLevel = { lvl -> bubble?.post { bubble?.level = lvl }; RecState.set { it.copy(level = lvl) } },
        ).also { it.start() }
        pipeline.kick() // creates the Doc right away
        acquireWakeLock()
        bubble?.recording = true
        bubble?.keepScreenOn = prefs.keepScreenOn // keeps the screen on over any app while recording
        RecState.set { it.copy(recording = true, startedAt = System.currentTimeMillis(), docUrl = null, lastLines = emptyList(), error = null) }
        updateNotification()
    }

    private fun stopRecording() {
        val r = recorder ?: return
        recorder = null
        r.stop()
        pipeline.activeSession = null
        pipeline.kick()
        releaseWakeLock()
        bubble?.post { bubble?.recording = false; bubble?.level = 0f; bubble?.keepScreenOn = false }
        RecState.set { it.copy(recording = false, level = 0f) }
        updateNotification()
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "voicenotes:rec").apply { acquire(6 * 60 * 60 * 1000L) }
    }

    private fun releaseWakeLock() { wakeLock?.takeIf { it.isHeld }?.release(); wakeLock = null }

    // ---------------------------------------------------------------- pipeline callbacks

    override fun onStatus(pending: Int, error: String?) {
        this.pending = pending
        this.status = error
        bubble?.post { bubble?.pending = pending; bubble?.error = error != null }
        RecState.set { it.copy(pending = pending, error = error) }
        updateNotification()
    }

    override fun onText(line: String) = RecState.addLine(line)

    override fun onDocReady(sessionDir: File, url: String) {
        if (sessionDir == session) RecState.set { it.copy(docUrl = url) }
        if (autoOpenFor == sessionDir) {
            autoOpenFor = null
            openUrl(url)
        }
        updateNotification()
    }

    private fun openDoc() {
        val url = pipeline.docUrlOf(session) ?: prefs.lastDocUrl.ifEmpty { null }
        if (url == null) toast("Le Google Doc n'est pas encore créé") else openUrl(url)
    }

    private fun openUrl(url: String) {
        // LAUNCH_ADJACENT: in split screen, the Doc opens in the other half of the screen.
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
        runCatching { startActivity(i) }.onFailure { toast("Impossible d'ouvrir le Doc") }
    }

    private fun openApp() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun toast(msg: String) {
        android.os.Handler(mainLooper).post { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
    }

    // ---------------------------------------------------------------- bubble

    @SuppressLint("ClickableViewAccessibility")
    private fun showBubble() {
        if (!Settings.canDrawOverlays(this) || bubble != null) return
        val size = (64 * resources.displayMetrics.density).toInt()
        val lp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // Each time the bubble is shown: right edge, vertically centred (it can still be dragged).
            val (sw, sh) = screenSize()
            x = sw - size; y = (sh - size) / 2
        }
        val v = BubbleView(this)
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        val longPress = ViewConfiguration.getLongPressTimeout().toLong()
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        var moved = false; var longFired = false
        val longRunnable = Runnable { longFired = true; v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); openDoc() }
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y
                    moved = false; longFired = false
                    v.postDelayed(longRunnable, longPress)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) { moved = true; v.removeCallbacks(longRunnable) }
                    if (moved) { lp.x = startX + dx.toInt(); lp.y = startY + dy.toInt(); wm.updateViewLayout(v, lp) }
                }
                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(longRunnable)
                    if (!moved && !longFired) { v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); toggle() }
                }
                MotionEvent.ACTION_CANCEL -> v.removeCallbacks(longRunnable)
            }
            true
        }
        v.contentDescription = "Record On / Off"
        wm.addView(v, lp)
        bubble = v; params = lp
        v.pending = pipeline.pendingCount()
        // The bubble can be shown after recording started: reflect the current state.
        val rec = recorder?.isRunning == true
        v.recording = rec
        v.keepScreenOn = rec && prefs.keepScreenOn
    }

    /** Full screen size in pixels (status and navigation bars included, as overlays can cover them). */
    private fun screenSize(): Pair<Int, Int> =
        if (Build.VERSION.SDK_INT >= 30) wm.currentWindowMetrics.bounds.let { it.width() to it.height() }
        else resources.displayMetrics.let { it.widthPixels to it.heightPixels }

    private fun hideBubble() {
        bubble?.let { runCatching { wm.removeView(it) } }
        bubble = null
        RecState.set { it.copy(bubbleShown = false) }
    }

    // ---------------------------------------------------------------- notification

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Enregistrement", NotificationManager.IMPORTANCE_LOW))
    }

    private fun pi(action: String, code: Int) = PendingIntent.getService(
        this, code, Intent(this, BubbleService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun buildNotification(): Notification {
        val rec = recorder?.isRunning == true
        val title = if (rec) "● Enregistrement en cours" else "Notes vocales prêtes"
        val text = status ?: when {
            pending > 0 -> "$pending segment(s) en attente de transcription"
            rec -> "Record Off depuis l'app, la notification ou la bulle"
            else -> "Record On depuis l'app, la notification ou la bulle"
        }
        val content = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(content)
            .addAction(0, if (rec) "Record Off" else "Record On", pi(ACTION_TOGGLE, 1))
            .addAction(0, "Ouvrir le Doc", pi(ACTION_OPEN_DOC, 2))
            .addAction(0, "Fermer", pi(ACTION_CLOSE, 3))
            .build()
    }

    private fun updateNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
    }

    companion object {
        const val ACTION_TOGGLE = "lu.aaf.voicenotes.TOGGLE"
        const val ACTION_OPEN_DOC = "lu.aaf.voicenotes.OPEN_DOC"
        const val ACTION_CLOSE = "lu.aaf.voicenotes.CLOSE"
        const val ACTION_KICK = "lu.aaf.voicenotes.KICK"
        const val ACTION_START = "lu.aaf.voicenotes.START"
        const val ACTION_STOP = "lu.aaf.voicenotes.STOP"
        const val ACTION_SHOW_BUBBLE = "lu.aaf.voicenotes.SHOW_BUBBLE"
        const val ACTION_HIDE_BUBBLE = "lu.aaf.voicenotes.HIDE_BUBBLE"
        private const val CHANNEL = "recording"
        private const val NOTIF_ID = 42
        @Volatile var running = false

        /** Starts the service (from the visible app, as Android requires for the mic) and runs [action]. */
        fun start(ctx: Context, action: String? = null) =
            ContextCompat.startForegroundService(ctx, Intent(ctx, BubbleService::class.java).setAction(action))
        fun send(ctx: Context, action: String) {
            if (running) ctx.startService(Intent(ctx, BubbleService::class.java).setAction(action))
        }
    }
}
