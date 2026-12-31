package com.dodgeai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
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
    private val running = AtomicBoolean(false)
    private var lastNs = 0L
    private var playerX = 0.5f
    private var playerY = 0.5f

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotification()
        val code = intent?.getIntExtra("resultCode", 0) ?: 0
        val data = intent?.getParcelableExtra<Intent>("projectionData") ?: return START_NOT_STICKY
        playerX = (intent?.getFloatExtra("playerX", 0.5f) ?: 0.5f).coerceIn(0f, 1f)
        playerY = (intent?.getFloatExtra("playerY", 0.5f) ?: 0.5f).coerceIn(0f, 1f)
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
        display = projection?.createVirtualDisplay(
            "DodgeAI-screen", width, height, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader?.surface, null, null
        )
        running.set(true)
        return START_STICKY
    }

    private fun analyze(image: Image) {
        if (!running.get()) return
        val plane = image.planes[0]
        val buffer = plane.buffer
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        val now = System.nanoTime()
        val dt = if (lastNs == 0L) 1f / 30f else ((now - lastNs) / 1e9).toFloat().coerceIn(0.005f, 0.1f)
        lastNs = now
        // Fixed calibrated screen position; automatic player tracking is still pending.
        NativeEngine.processRgba(
            bytes, image.width, image.height, plane.rowStride,
            playerX, playerY, 0f, 0f, dt
        )
        // Native output: [dodgeX, dodgeY, threatLevel, detectedCount].
        // Touch control and a live diagnostic overlay are not implemented yet.
    }

    private fun createNotification() {
        val channel = "dodgeai_capture"
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(channel, "DodgeAI capture", NotificationManager.IMPORTANCE_LOW))
        }
        val notification = if (Build.VERSION.SDK_INT >= 26)
            Notification.Builder(this, channel).setContentTitle("DodgeAI").setContentText("Analyse d'écran active").setSmallIcon(android.R.drawable.ic_menu_compass).build()
        else Notification.Builder(this).setContentTitle("DodgeAI").setContentText("Analyse d'écran active").setSmallIcon(android.R.drawable.ic_menu_compass).build()
        startForeground(7, notification)
    }

    override fun onDestroy() {
        running.set(false)
        display?.release(); reader?.close(); projection?.stop()
        NativeEngine.reset()
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
}
