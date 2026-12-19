package com.cybertkr.suboverlay.overlay

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import com.cybertkr.suboverlay.MainActivity
import com.cybertkr.suboverlay.R
import com.cybertkr.suboverlay.SubtitleRepository
import com.cybertkr.suboverlay.core.TimelineEngine
import com.cybertkr.suboverlay.sync.SyncHub

class OverlayService : LifecycleService() {

    companion object {
        @Volatile private var instance: OverlayService? = null

        fun applyLiveConfig(alphaPercent: Int, fadeSeconds: Int) {
            val s = instance ?: return
            s.mainHandler.post {
                if (s::bubble.isInitialized) s.bubble.applyIdleConfig(alphaPercent, fadeSeconds)
            }
        }

        /** Netflix must have been the active window this recently for subtitles to be drawn. */
        private const val NETFLIX_VISIBLE_MS = 1_500L
    }

    private lateinit var wm: WindowManager
    private lateinit var subtitleView: SubtitleView
    private lateinit var bubble: ControlBubble
    private var srtEndMs: Long = 0L
    private var userOffsetMs = 0L
    private val settings by lazy { com.cybertkr.suboverlay.SettingsStore(this) }

    private val sync get() = SyncHub.engine
    private var engine = TimelineEngine(emptyList())
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ticker = Handler(Looper.getMainLooper())
    private val tickRunnable = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            // Subtitle time = media position + the user's per-file offset.
            val pos = sync.position(now) + userOffsetMs
            val netflixOnScreen = now - SyncHub.netflixSeenAt < NETFLIX_VISIBLE_MS
            val show = netflixOnScreen && sync.showsSubtitles
            subtitleView.setLine(if (show) engine.cueAt(pos)?.text else null)
            if (this@OverlayService::bubble.isInitialized) {
                val total = sync.durationMs.takeIf { it > 0 } ?: srtEndMs
                bubble.updateTime(sync.position(now).coerceIn(0, total), total)
                bubble.updateState(sync.state, userOffsetMs)
            }
            ticker.postDelayed(this, 30)
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        userOffsetMs = com.cybertkr.suboverlay.SubtitleRepository.savedOffsetMs
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        startAsForeground()
        addSubtitleWindow()
        engine = TimelineEngine(SubtitleRepository.cues)
        srtEndMs = SubtitleRepository.cues.maxOfOrNull { it.endMs } ?: 0L
        ticker.post(tickRunnable)
        addBubble()
        lifecycleScope.launch {
            val alpha = settings.getIdleAlphaPercent()
            val secs = settings.getFadeSeconds()
            if (this@OverlayService::bubble.isInitialized) bubble.applyIdleConfig(alpha, secs)
        }
    }

    private fun addBubble() {
        val bubbleParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 24; y = 160 }

        bubble = ControlBubble(this, wm, bubbleParams, object : ControlBubble.Callbacks {
            override fun onNudge(deltaMs: Long) {
                userOffsetMs += deltaMs
                SyncHub.log.add(SystemClock.elapsedRealtime(), "OFFSET", "offset=$userOffsetMs")
                val t = com.cybertkr.suboverlay.SubtitleRepository.title
                if (t != null) lifecycleScope.launch { settings.setOffset(t, userOffsetMs) }
            }
            override fun onManualToggle() {
                sync.manualToggle(SystemClock.elapsedRealtime())
            }
            override fun onClose() { stopSelf() }
        })
        wm.addView(bubble.view(), bubbleParams)
    }

    private fun addSubtitleWindow() {
        subtitleView = SubtitleView(this)
        val subtitleParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = 160
        }
        wm.addView(subtitleView, subtitleParams)
    }

    private fun startAsForeground() {
        val channelId = "suboverlay"
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(channelId, "SubOverlay", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(this, channelId)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(1, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, notif)
        }
    }

    override fun onBind(intent: Intent): IBinder? { super.onBind(intent); return null }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (this::bubble.isInitialized) bubble.reclampToEdge()
    }

    override fun onDestroy() {
        ticker.removeCallbacks(tickRunnable)
        if (this::bubble.isInitialized) wm.removeView(bubble.view())
        if (this::subtitleView.isInitialized) wm.removeView(subtitleView)
        instance = null
        super.onDestroy()
    }
}
