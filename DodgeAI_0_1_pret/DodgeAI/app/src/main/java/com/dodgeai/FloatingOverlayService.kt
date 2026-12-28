package com.dodgeai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class FloatingOverlayService : Service() {
    companion object {
        private const val CHANNEL_ID = "dodgeai_overlay"
        private const val NOTIFICATION_ID = 8
    }

    private lateinit var wm: WindowManager
    private var hitboxView: HitboxView? = null
    private var menuView: LinearLayout? = null
    private var menuParams: WindowManager.LayoutParams? = null
    private var playerStatusView: TextView? = null
    private var hitboxesEnabled = true
    private var menuExpanded = true
    private var initialized = false
    @Volatile private var playerX = -1f
    @Volatile private var playerY = -1f
    @Volatile private var playerFound = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != CaptureService.ACTION_ANALYSIS) return
            playerFound = intent.getBooleanExtra(CaptureService.EXTRA_PLAYER_FOUND, false)
            playerX = intent.getFloatExtra(CaptureService.EXTRA_PLAYER_X, -1f)
            playerY = intent.getFloatExtra(CaptureService.EXTRA_PLAYER_Y, -1f)
            val ocrText = intent.getStringExtra(CaptureService.EXTRA_OCR_TEXT)
                ?.take(90) ?: "Aucun retour OCR"
            playerStatusView?.text = if (validPlayerPosition()) {
                "🟢 Fs astral détecté • hitbox affichée"
            } else {
                "Pseudo non détecté • OCR : $ocrText"
            }
            hitboxView?.invalidate()
        }
    }

    override fun onCreate() {
        super.onCreate()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        startAsForegroundService()
        if (!initialized) initializeOverlay()
        return START_STICKY
    }

    private fun startAsForegroundService() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "DodgeAI — menu flottant", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("DodgeAI actif")
                .setContentText("Le menu flottant reste disponible au-dessus du jeu.")
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("DodgeAI actif")
                .setContentText("Le menu flottant reste disponible au-dessus du jeu.")
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setOngoing(true)
                .build()
        }
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun initializeOverlay() {
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        hitboxView = HitboxView(this)
        val layerParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        wm.addView(hitboxView, layerParams)
        buildMenu()
        val filter = IntentFilter(CaptureService.ACTION_ANALYSIS)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(receiver, filter)
        }
        initialized = true
    }

    private fun buildMenu() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 16, 22, 16)
            setBackgroundColor(Color.argb(240, 20, 25, 38))
        }
        val title = TextView(this).apply {
            text = "DODGEAI • LIVE"
            setTextColor(Color.WHITE)
            textSize = 15f
        }
        playerStatusView = TextView(this).apply {
            text = "Recherche du pseudo vert Fs astral…"
            setTextColor(Color.LTGRAY)
            textSize = 11f
        }
        val toggle = Button(this).apply {
            text = "Hitbox : ACTIVÉE"
            setOnClickListener {
                hitboxesEnabled = !hitboxesEnabled
                text = if (hitboxesEnabled) "Hitbox : ACTIVÉE" else "Hitbox : DÉSACTIVÉE"
                hitboxView?.invalidate()
            }
        }
        val unavailable = TextView(this).apply {
            text = "🔵 Alliés / 🔴 Ennemis : détection à développer"
            setTextColor(Color.LTGRAY)
            textSize = 11f
        }
        val minimize = Button(this).apply {
            text = "Réduire le menu"
            setOnClickListener {
                menuExpanded = !menuExpanded
                playerStatusView?.visibility = if (menuExpanded) View.VISIBLE else View.GONE
                toggle.visibility = if (menuExpanded) View.VISIBLE else View.GONE
                unavailable.visibility = if (menuExpanded) View.VISIBLE else View.GONE
                text = if (menuExpanded) "Réduire le menu" else "Ouvrir le menu"
            }
        }
        panel.addView(title)
        panel.addView(playerStatusView)
        panel.addView(toggle)
        panel.addView(unavailable)
        panel.addView(minimize)
        menuView = panel
        menuParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 18
            y = 90
        }
        panel.setOnTouchListener(object : View.OnTouchListener {
            var downX = 0f
            var downY = 0f
            var startX = 0
            var startY = 0
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                val p = menuParams ?: return false
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.rawX
                        downY = e.rawY
                        startX = p.x
                        startY = p.y
                        return false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        p.x = startX + (e.rawX - downX).toInt()
                        p.y = startY + (e.rawY - downY).toInt()
                        wm.updateViewLayout(panel, p)
                        return true
                    }
                }
                return false
            }
        })
        wm.addView(panel, menuParams)
    }

    private fun validPlayerPosition(): Boolean =
        playerFound && playerX.isFinite() && playerY.isFinite() &&
            playerX in 0f..1f && playerY in 0f..1f

    private inner class HitboxView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
            color = Color.GREEN
        }
        private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.GREEN
            textSize = 30f
            style = Paint.Style.FILL
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (!hitboxesEnabled || !validPlayerPosition() || width <= 0 || height <= 0) return
            // OCR coordinates are normalized against the captured display dimensions.
            // Scaling by this overlay's dimensions also supports landscape and split-screen.
            val cx = playerX * width
            val cy = playerY * height
            val halfW = (width * 0.022f).coerceAtLeast(24f)
            val halfH = (height * 0.038f).coerceAtLeast(30f)
            val box = RectF(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
            canvas.drawRoundRect(box, 8f, 8f, paint)
            canvas.drawText("TOI • Fs astral", box.left, (box.top - 10f).coerceAtLeast(30f), label)
        }
    }

    override fun onDestroy() {
        if (initialized) {
            try { unregisterReceiver(receiver) } catch (_: Exception) {}
            hitboxView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
            menuView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        }
        hitboxView = null
        menuView = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
