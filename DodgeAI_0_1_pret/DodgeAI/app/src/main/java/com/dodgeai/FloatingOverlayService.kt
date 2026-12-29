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
    private var warningView: TextView? = null
    private var hitboxesEnabled = true
    private var menuExpanded = true
    private var initialized = false
    @Volatile private var tracks = FloatArray(0)
    @Volatile private var detections = FloatArray(0)
    @Volatile private var visionReady = false
    @Volatile private var cloudStatus = "En attente de la première réponse Roboflow…"
    @Volatile private var captureWidth = 0
    @Volatile private var captureHeight = 0

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != CaptureService.ACTION_ANALYSIS) return
            tracks = intent.getFloatArrayExtra(CaptureService.EXTRA_PLAYERS) ?: FloatArray(0)
            detections = intent.getFloatArrayExtra(CaptureService.EXTRA_DETECTIONS) ?: FloatArray(0)
            visionReady = intent.getBooleanExtra(CaptureService.EXTRA_VISION_READY, false)
            cloudStatus = intent.getStringExtra(CaptureService.EXTRA_CLOUD_STATUS) ?: "Statut Roboflow inconnu"
            captureWidth = intent.getIntExtra(CaptureService.EXTRA_CAPTURE_WIDTH, 0)
            captureHeight = intent.getIntExtra(CaptureService.EXTRA_CAPTURE_HEIGHT, 0)
            val count = if (visionReady) detections.size / 6 else tracks.size / TRACK_SIZE
            statusView?.text = if (visionReady) "$count objet(s) détecté(s) • écran ${captureWidth}×${captureHeight}" else "$count zone(s) de mouvement • classification indisponible"
            warningView?.apply {
                text = if (visionReady) "Roboflow : Brawlers et projectiles génériques visibles. Équipe non déterminée = cadre neutre.\n$cloudStatus" else "Cadres gris = mouvement seulement, pas une identification de Brawler.\n$cloudStatus"
                setTextColor(if (visionReady) Color.rgb(120, 220, 150) else Color.rgb(255, 205, 115))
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
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_SECURE,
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
            text = "DODGEAI  •  V0.9"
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
        addLegendRow(legend, Color.rgb(50, 220, 110), "Joueur identifié")
        addLegendRow(legend, Color.rgb(255, 75, 75), "Ennemis identifiés")
        addLegendRow(legend, Color.rgb(65, 155, 255), "Alliés identifiés")
        addLegendRow(legend, Color.rgb(255, 210, 45), "Projectiles ennemis identifiés")
        addLegendRow(legend, Color.rgb(190, 200, 215), "Brawler (équipe inconnue)")
        addLegendRow(legend, Color.rgb(190, 200, 215), "Projectile (propriétaire inconnu)")

        warningView = TextView(this).apply {
            text = "Chargement du modèle IA…"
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
                warningView?.visibility = if (menuExpanded) View.VISIBLE else View.GONE
                toggleButton?.visibility = if (menuExpanded) View.VISIBLE else View.GONE
                text = if (menuExpanded) "Réduire" else "Ouvrir"
            }
        }

        panel.addView(title)
        panel.addView(statusView)
        panel.addView(legendTitle)
        panel.addView(legend)
        panel.addView(warningView)
        panel.addView(toggleButton)
        panel.addView(minimize)

        menuView = panel
        menuParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_SECURE,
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
                        5, 6 -> Color.rgb(190, 200, 215)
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
                        5 -> "BRAWLER"
                        6 -> "PROJECTILE"
                        else -> "OBJET"
                    }
                    canvas.drawText("$label ${(confidence * 100).toInt()}%", box.left, (box.top - 7f).coerceAtLeast(22f), textPaint)
                    i += 6
                }
            } else {
                // Honest fallback: show motion regions as neutral grey, never as identified characters.
                val values = tracks
                boxPaint.color = Color.rgb(170, 180, 195)
                textPaint.color = Color.rgb(205, 215, 225)
                var i = 0
                while (i + 5 < values.size) {
                    val left = values[i] * width
                    val top = values[i + 1] * height
                    val boxW = (values[i + 2] * width).coerceAtLeast(5f)
                    val boxH = (values[i + 3] * height).coerceAtLeast(5f)
                    val box = RectF(left - boxW / 2f, top - boxH / 2f, left + boxW / 2f, top + boxH / 2f)
                    canvas.drawRoundRect(box, 7f, 7f, boxPaint)
                    canvas.drawText("MOUVEMENT", box.left, (box.top - 7f).coerceAtLeast(22f), textPaint)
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
