package com.dodgeai

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.PixelFormat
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
    private lateinit var wm: WindowManager
    private var hitboxView: HitboxView? = null
    private var menuView: LinearLayout? = null
    private var menuParams: WindowManager.LayoutParams? = null
    private var hitboxesEnabled = true
    private var menuExpanded = true
    private var playerX = -1f
    private var playerY = -1f

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != CaptureService.ACTION_ANALYSIS) return
            playerX = intent.getFloatExtra(CaptureService.EXTRA_PLAYER_X, -1f)
            playerY = intent.getFloatExtra(CaptureService.EXTRA_PLAYER_Y, -1f)
            hitboxView?.invalidate()
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return }
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        hitboxView = HitboxView(this)
        val layerParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        wm.addView(hitboxView, layerParams)
        buildMenu()
        val filter = IntentFilter(CaptureService.ACTION_ANALYSIS)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(receiver, filter)
    }

    private fun buildMenu() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 16, 22, 16)
            setBackgroundColor(Color.argb(235, 20, 25, 38))
        }
        val title = TextView(this).apply {
            text = "DODGEAI  •  LIVE"
            setTextColor(Color.WHITE); textSize = 15f
        }
        val state = TextView(this).apply {
            text = "Hitbox joueur : estimation OCR"
            setTextColor(Color.LTGRAY); textSize = 11f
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
            setTextColor(Color.LTGRAY); textSize = 11f
        }
        val minimize = Button(this).apply {
            text = "Réduire le menu"
            setOnClickListener {
                menuExpanded = !menuExpanded
                state.visibility = if (menuExpanded) View.VISIBLE else View.GONE
                toggle.visibility = if (menuExpanded) View.VISIBLE else View.GONE
                unavailable.visibility = if (menuExpanded) View.VISIBLE else View.GONE
                text = if (menuExpanded) "Réduire le menu" else "Ouvrir le menu"
            }
        }
        panel.addView(title); panel.addView(state); panel.addView(toggle)
        panel.addView(unavailable); panel.addView(minimize)
        menuView = panel
        menuParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 18; y = 90 }
        panel.setOnTouchListener(object : View.OnTouchListener {
            var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                val p = menuParams ?: return false
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> { downX=e.rawX; downY=e.rawY; startX=p.x; startY=p.y; return false }
                    MotionEvent.ACTION_MOVE -> { p.x=startX+(e.rawX-downX).toInt(); p.y=startY+(e.rawY-downY).toInt(); wm.updateViewLayout(panel,p); return true }
                }
                return false
            }
        })
        wm.addView(panel, menuParams)
    }

    private inner class HitboxView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 4f; color = Color.GREEN
        }
        private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.GREEN; textSize = 30f; style = Paint.Style.FILL
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (!hitboxesEnabled || playerX !in 0f..1f || playerY !in 0f..1f) return
            val cx = playerX * width
            val cy = playerY * height
            val box = RectF(cx-30f, cy-38f, cx+30f, cy+38f)
            canvas.drawRoundRect(box, 8f, 8f, paint)
            canvas.drawText("TOI • Fs astral", box.left, box.top-10f, label)
        }
    }

    override fun onDestroy() {
        try { unregisterReceiver(receiver) } catch (_: Exception) {}
        hitboxView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        menuView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        hitboxView = null; menuView = null
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
}
