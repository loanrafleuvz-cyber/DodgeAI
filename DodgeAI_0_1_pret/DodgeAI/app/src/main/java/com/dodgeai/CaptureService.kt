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
import android.view.WindowManager
import java.util.concurrent.atomic.AtomicBoolean

class CaptureService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var detector: TfliteDetector? = null
    private val running = AtomicBoolean(false)
    private var lastNs = 0L
    private var playerX = 0.5f
    private var playerY = 0.5f

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotification()
        val code = intent?.getIntExtra("resultCode", 0) ?: 0
        val data = intent?.getParcelableExtra<Intent>("projectionData") ?: return START_NOT_STICKY
        playerX = (intent.getFloatExtra("playerX", 0.5f)).coerceIn(0f, 1f)
        playerY = (intent.getFloatExtra("playerY", 0.5f)).coerceIn(0f, 1f)
        try { detector = TfliteDetector(this) } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = mgr.getMediaProjection(code, data)
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        reader?.setOnImageAvailableListener({ source ->
            val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
            try { analyze(image) } finally { image.close() }
        }, null)
        display = projection?.createVirtualDisplay("DodgeAI-screen", width, height, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader?.surface, null, null)
        running.set(true)
        return START_STICKY
    }

    private fun analyze(image: Image) {
        if (!running.get()) return
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = (rowStride - pixelStride * image.width) / pixelStride
        val paddedWidth = image.width + rowPadding
        val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(buffer)
        val bitmap = if (paddedWidth == image.width) padded else Bitmap.createBitmap(padded, 0, 0, image.width, image.height).also { padded.recycle() }
        try {
            val detections = detector?.detect(bitmap) ?: emptyList()
            val player = detections.filter { it.classId == TfliteDetector.PLAYER }.maxByOrNull { it.confidence }
            if (player != null) { playerX = player.centerX; playerY = player.centerY }
            val projectiles = detections.filter { it.classId == TfliteDetector.PROJECTILE && it.confidence >= 0.30f }
            val centers = FloatArray(projectiles.size * 2)
            for (i in projectiles.indices) {
                centers[i * 2] = projectiles[i].centerX
                centers[i * 2 + 1] = projectiles[i].centerY
            }
            val now = System.nanoTime()
            val dt = if (lastNs == 0L) 1f/30f else ((now-lastNs)/1e9).toFloat().coerceIn(0.005f,0.12f)
            lastNs = now
            NativeEngine.processDetections(centers, playerX, playerY, dt)
        } finally { bitmap.recycle() }
    }

    private fun createNotification() {
        val channel = "dodgeai_capture"
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(channel, "DodgeAI capture", NotificationManager.IMPORTANCE_LOW))
        }
        val notification = if (Build.VERSION.SDK_INT >= 26)
            Notification.Builder(this, channel).setContentTitle("DodgeAI").setContentText("Détection IA et analyse d'esquive actives").setSmallIcon(android.R.drawable.ic_menu_compass).build()
        else Notification.Builder(this).setContentTitle("DodgeAI").setContentText("Détection IA et analyse d'esquive actives").setSmallIcon(android.R.drawable.ic_menu_compass).build()
        startForeground(7, notification)
    }
    override fun onDestroy() {
        running.set(false)
        display?.release(); reader?.close(); projection?.stop(); detector?.close()
        NativeEngine.reset()
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
}
