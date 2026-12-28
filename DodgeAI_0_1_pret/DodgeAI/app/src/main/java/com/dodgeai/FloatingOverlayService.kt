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
import kotlin.math.sqrt

/**
 * Overlay v0.6 preview.
 *
 * The current native engine only returns generic motion tracks (x,y,w,h,vx,vy).
 * It does NOT identify player/enemy/projectile classes. Therefore tracks are
 * intentionally drawn neutral instead of assigning misleading team colours.
 */
class FloatingOverlayService : Service() {
    companion object {
        private const val CHANNEL_ID = "dodgeai_overlay"
        private const val NOTIFICATION_ID = 8
        private const val TRACK_SIZE = 6
    }

    private lateinit var wm: WindowManager
    private var hitboxView: HitboxView? = null
    private var menuView: LinearLayout? = null
    private var menuParams: WindowManager.LayoutParams? = null
    private var statusView: TextView? = null
    private var toggleButton: Button? = null
    private var hitboxesEnabled = true
    private var menuExpanded = true
    private var initialized = false
    @Volatile private var tracks = FloatArray(0)
    @Volatile private var detections = FloatArray(0)
    @Volatile private var visionReady = false
    @Volatile private var captureWidth = 0
    @Volatile private var captureHeight = 0

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != CaptureService.ACTION_ANALYSIS) return
            tracks = intent.getFloatArrayExtra(CaptureService.EXTRA_PLAYERS) ?: FloatArray(0)
            detections = intent.getFloatArrayExtra(CaptureService.EXTRA_DETECTIONS) ?: FloatArray(0)
            visionReady = intent.getBooleanExtra(CaptureService.EXTRA_VISION_READY, false)
            captureWidth = intent.getIntExtra(CaptureService.EXTRA_CAPTURE_WIDTH, 0)
            captureHeight = intent.getIntExtra(CaptureService.EXTRA_CAPTURE_HEIGHT, 0)
            val count = if (visionReady) detections.size / 6 else tracks.size / TRACK_SIZE
            statusView?.text = if (count == 0) {
                "Aucun mouvement suivi"
            } else {
                if (visionReady) "$count objet(s) reconnu(s) par IA" else "$count mouvement(s) suivi(s) • modèle IA absent"
            }
            hitboxView?.invalidate()
        }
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
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notification = builder
            .setContentTitle("DodgeAI actif")
            .setContentText("Suivi visuel expérimental")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()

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

    private fun addLegendRow(panel: LinearLayout, color: Int, label: String) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 3, 0, 3)
        }
        val swatch = View(this).apply { setBackgroundColor(color) }
        row.addView(swatch, LinearLayout.LayoutParams(12, 12))
        val text = TextView(this).apply {
            this.text = label
            setTextColor(Color.LTGRAY)
            textSize = 11f
            setPadding(9, 0, 0, 0)
        }
        row.addView(text)
        panel.addView(row)
    }

    private fun buildMenu() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 14, 18, 14)
            setBackgroundColor(Color.argb(242, 18, 24, 36))
        }
        val title = TextView(this).apply {
            text = "DODGEAI  •  V0.6"
            setTextColor(Color.WHITE)
            textSize = 15f
            setTypeface(null, android.graphics.Typeface.BOLD)
        }
        statusView = TextView(this).apply {
            text = "Initialisation du suivi…"
            setTextColor(Color.LTGRAY)
            textSize = 11f
            setPadding(0, 7, 0, 7)
        }
        val legendTitle = TextView(this).apply {
            text = "AFFICHAGE CIBLE"
            setTextColor(Color.WHITE)
            textSize = 10f
            setPadding(0, 5, 0, 2)
        }
        val legend = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        addLegendRow(legend, Color.rgb(50, 220, 110), "Joueur")
        addLegendRow(legend, Color.rgb(255, 75, 75), "Ennemis")
        addLegendRow(legend, Color.rgb(255, 210, 45), "Projectiles ennemis")

        val warning = TextView(this).apply {
            text = "Le modèle dodgeai_yolo.tflite doit être installé dans assets pour activer les couleurs IA."
            setTextColor(Color.rgb(255, 205, 115))
            textSize = 10f
            setPadding(0, 8, 0, 8)
        }
        toggleButton = Button(this).apply {
            text = "Pistes : ACTIVÉES"
            setOnClickListener {
                hitboxesEnabled = !hitboxesEnabled
                text = if (hitboxesEnabled) "Pistes : ACTIVÉES" else "Pistes : DÉSACTIVÉES"
                hitboxView?.invalidate()
            }
        }
        val minimize = Button(this).apply {
            text = "Réduire"
            setOnClickListener {
                menuExpanded = !menuExpanded
                statusView?.visibility = if (menuExpanded) View.VISIBLE else View.GONE
                legendTitle.visibility = if (menuExpanded) View.VISIBLE else View.GONE
                legend.visibility = if (menuExpanded) View.VISIBLE else View.GONE
                warning.visibility = if (menuExpanded) View.VISIBLE else View.GONE
                toggleButton?.visibility = if (menuExpanded) View.VISIBLE else View.GONE
                text = if (menuExpanded) "Réduire" else "Ouvrir"
            }
        }

        panel.addView(title)
        panel.addView(statusView)
        panel.addView(legendTitle)
        panel.addView(legend)
        panel.addView(warning)
        panel.addView(toggleButton)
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

    private inner class HitboxView(context: Context) : View(context) {
        private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.5f
            color = Color.rgb(185, 195, 210)
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            textSize = 24f
            color = Color.rgb(225, 230, 238)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (!hitboxesEnabled || width <= 0 || height <= 0) return
            if (visionReady) {
                val values = detections
                var i = 0
                while (i + 5 < values.size) {
                    val sourceW = captureWidth.takeIf { it > 0 }?.toFloat() ?: width.toFloat()
                    val sourceH = captureHeight.takeIf { it > 0 }?.toFloat() ?: height.toFloat()
                    val sx = width.toFloat() / sourceW
                    val sy = height.toFloat() / sourceH
                    val cx = values[i] * sourceW * sx
                    val cy = values[i + 1] * sourceH * sy
                    val halfW = (values[i + 2] * sourceW * sx * 0.5f).coerceAtLeast(5f)
                    val halfH = (values[i + 3] * sourceH * sy * 0.5f).coerceAtLeast(5f)
                    val classId = values[i + 4].toInt()
                    val confidence = values[i + 5]
                    boxPaint.color = when (classId) {
                        0 -> Color.rgb(50, 220, 110)
                        1 -> Color.rgb(255, 75, 75)
                        2, 4 -> Color.rgb(65, 155, 255)
                        3 -> Color.rgb(255, 210, 45)
                        else -> Color.LTGRAY
                    }
                    textPaint.color = boxPaint.color
                    val box = RectF(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
                    canvas.drawRoundRect(box, 7f, 7f, boxPaint)
                    val label = when (classId) {
                        0 -> "JOUEUR"
                        1 -> "ENNEMI"
                        2 -> "ALLIÉ"
                        3 -> "PROJECTILE"
                        4 -> "TIR ALLIÉ"
                        else -> "OBJET"
                    }
                    canvas.drawText("$label ${(confidence * 100).toInt()}%", box.left, (box.top - 7f).coerceAtLeast(22f), textPaint)
                    i += 6
                }
            } else {
                val values = tracks
                boxPaint.color = Color.rgb(185, 195, 210)
                textPaint.color = Color.rgb(225, 230, 238)
                var i = 0
                while (i + 5 < values.size) {
                    val sourceW = captureWidth.takeIf { it > 0 }?.toFloat() ?: width.toFloat()
                    val sourceH = captureHeight.takeIf { it > 0 }?.toFloat() ?: height.toFloat()
                    val sx = width.toFloat() / sourceW
                    val sy = height.toFloat() / sourceH
                    val cx = values[i] * sourceW * sx
                    val cy = values[i + 1] * sourceH * sy
                    val halfW = (values[i + 2] * sourceW * sx * 0.5f).coerceAtLeast(12f)
                    val halfH = (values[i + 3] * sourceH * sy * 0.5f).coerceAtLeast(14f)
                    val vx = values[i + 4]
                    val vy = values[i + 5]
                    val speed = sqrt(vx * vx + vy * vy)
                    val box = RectF(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
                    canvas.drawRoundRect(box, 7f, 7f, boxPaint)
                    canvas.drawText("NON CLASSÉ", box.left, (box.top - 7f).coerceAtLeast(22f), textPaint)
                    if (speed > 0.015f) canvas.drawLine(cx, cy, cx + vx * width * 0.20f, cy + vy * height * 0.20f, boxPaint)
                    i += TRACK_SIZE
                }
            }
        }
    }

    override fun onDestroy() {
        if (initialized) {
            try { unregisterReceiver(receiver) } catch (_: Exception) {}
            hitboxView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
            menuView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        }
        initialized = false
        hitboxView = null
        menuView = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
