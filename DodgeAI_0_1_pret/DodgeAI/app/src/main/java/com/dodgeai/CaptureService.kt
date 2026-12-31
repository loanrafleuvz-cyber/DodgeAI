package com.dodgeai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.WindowManager
import java.util.concurrent.atomic.AtomicBoolean

class CaptureService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var detector: TfliteDetector? = null
    private var overlay: DodgeOverlayView? = null
    private var windowManager: WindowManager? = null
    private val running = AtomicBoolean(false)
    private var lastNs = 0L
    private var playerX = 0.5f
    private var playerY = 0.5f

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotification("Initialisation du détecteur…")
        val code = intent?.getIntExtra("resultCode", 0) ?: 0
        val data = intent?.getParcelableExtra<Intent>("projectionData") ?: run {
            stopSelf(); return START_NOT_STICKY
        }
        playerX = intent.getFloatExtra("playerX", 0.5f).coerceIn(0f, 1f)
        playerY = intent.getFloatExtra("playerY", 0.5f).coerceIn(0f, 1f)
        try { detector = TfliteDetector(this) } catch (_: Exception) {
            createNotification("Erreur : modèle TFLite non chargé")
            stopSelf()
            return START_NOT_STICKY
        }
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = manager.getMediaProjection(code, data)
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        showOverlay(width, height)
        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        reader?.setOnImageAvailableListener({ source ->
            val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
            try { analyze(image) } catch (_: Exception) {
                overlay?.setStatus("Analyse : erreur de traitement")
            } finally { image.close() }
        }, null)
        display = projection?.createVirtualDisplay(
            "DodgeAI-screen", width, height, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader?.surface, null, null
        )
        running.set(true)
        getSharedPreferences("dodgeai_calibration", MODE_PRIVATE).edit().putBoolean("tracking_enabled", true).apply()
        overlay?.setStatus("SUIVI ACTIVÉ • analyse en cours")
        createNotification("IA activée • analyse de l’écran en cours")
        return START_NOT_STICKY
    }

    private fun showOverlay(width: Int, height: Int) {
        if (Build.VERSION.SDK_INT >= 23 && !android.provider.Settings.canDrawOverlays(this)) return
        try {
            windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
            val view = DodgeOverlayView(this, width, height)
            val type = if (Build.VERSION.SDK_INT >= 26)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else WindowManager.LayoutParams.TYPE_PHONE
            val params = WindowManager.LayoutParams(
                width, height, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.TOP or Gravity.START }
            windowManager?.addView(view, params)
            overlay = view
        } catch (_: Exception) { overlay = null }
    }

    private fun analyze(image: Image) {
        if (!running.get()) return
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowPadding = (plane.rowStride - pixelStride * image.width) / pixelStride
        val paddedWidth = image.width + rowPadding
        val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(buffer)
        val bitmap = if (paddedWidth == image.width) padded
            else Bitmap.createBitmap(padded, 0, 0, image.width, image.height).also { padded.recycle() }
        try {
            val detections = detector?.detect(bitmap) ?: emptyList()
            val player = detections.filter { it.classId == TfliteDetector.PLAYER }
                .maxByOrNull { it.confidence }
            if (player != null) { playerX = player.centerX; playerY = player.centerY }
            val projectiles = detections.filter {
                it.classId == TfliteDetector.PROJECTILE && it.confidence >= 0.18f
            }
            val centers = FloatArray(projectiles.size * 2)
            for (i in projectiles.indices) {
                centers[i * 2] = projectiles[i].centerX
                centers[i * 2 + 1] = projectiles[i].centerY
            }
            val now = System.nanoTime()
            val dt = if (lastNs == 0L) 1f / 30f
                else ((now - lastNs) / 1e9).toFloat().coerceIn(0.005f, 0.12f)
            lastNs = now
            val advice = NativeEngine.processDetections(centers, playerX, playerY, dt)
            val dx = advice.getOrElse(0) { 0f }
            val dy = advice.getOrElse(1) { 0f }
            val risk = advice.getOrElse(2) { 0f }.coerceIn(0f, 1f)
            val count = advice.getOrElse(3) { 0f }.toInt()
            overlay?.update(dx, dy, risk, count, player != null, playerX, playerY, projectiles.size)
            if (now % 1_000_000_000L < 40_000_000L) {
                createNotification("IA active • $count objets suivis • risque ${(risk * 100).toInt()}%")
            }
        } finally { bitmap.recycle() }
    }

    private fun createNotification(message: String) {
        val channel = "dodgeai_capture"
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(channel, "DodgeAI capture", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification = if (Build.VERSION.SDK_INT >= 26)
            Notification.Builder(this, channel).setContentTitle("DodgeAI")
                .setContentText(message).setSmallIcon(android.R.drawable.ic_menu_compass).build()
        else Notification.Builder(this).setContentTitle("DodgeAI")
            .setContentText(message).setSmallIcon(android.R.drawable.ic_menu_compass).build()
        startForeground(7, notification)
    }

    override fun onDestroy() {
        running.set(false)
        getSharedPreferences("dodgeai_calibration", MODE_PRIVATE).edit().putBoolean("tracking_enabled", false).apply()
        try { overlay?.let { windowManager?.removeView(it) } } catch (_: Exception) {}
        overlay = null
        display?.release()
        reader?.close()
        projection?.stop()
        detector?.close()
        NativeEngine.reset()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
