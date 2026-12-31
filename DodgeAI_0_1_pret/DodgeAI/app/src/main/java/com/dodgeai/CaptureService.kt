package com.dodgeai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import java.util.concurrent.atomic.AtomicBoolean

class CaptureService : Service() {
    companion object { private const val TAG = "DodgeAI-Capture" } // Runtime diagnostics enabled
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var detector: TfliteDetector? = null
    private var overlay: DodgeOverlayView? = null
    private var windowManager: WindowManager? = null
    private var worker: HandlerThread? = null
    private var workerHandler: Handler? = null
    private val running = AtomicBoolean(false)
    private var lastNs = 0L
    private var playerX = 0.5f
    private var playerY = 0.5f
    private var frameCount = 0L
    private var overlayError = "cause inconnue"

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotification("Démarrage du service…")
        val code = intent?.getIntExtra("resultCode", 0) ?: 0
        val data = intent?.getParcelableExtra<Intent>("projectionData")
        if (data == null || code == 0) {
            fail("Autorisation de capture absente")
            return START_NOT_STICKY
        }
        playerX = intent.getFloatExtra("playerX", 0.5f).coerceIn(0f, 1f)
        playerY = intent.getFloatExtra("playerY", 0.5f).coerceIn(0f, 1f)
        try {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
            val width = metrics.widthPixels
            val height = metrics.heightPixels
            val overlayOk = showOverlay(width, height)
            overlay?.setStatus(if (overlayOk) "Initialisation du modèle…" else "ERREUR : autorise l’affichage par-dessus les applis")
            if (!overlayOk) {
                val reason = "Fenêtre flottante impossible : " + overlayError
                Log.e(TAG, reason)
                fail(reason)
                return START_NOT_STICKY
            }
            worker = HandlerThread("DodgeAI-Inference").also { it.start() }
            workerHandler = Handler(worker!!.looper)

            // Create the overlay before loading the model so initialization failures remain visible.
            detector = TfliteDetector(this)
            Log.i(TAG, "TFLite loaded; input/output=" + detector!!.tensorDescription())

            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(code, data)
                ?: throw IllegalStateException("MediaProjection indisponible")
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.w(TAG, "MediaProjection stopped by system/user")
                    overlay?.setStatus("CAPTURE ARRÊTÉE par Android")
                    stopSelf()
                }
            }, workerHandler)

            reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
            reader!!.setOnImageAvailableListener({ source ->
                val image = try { source.acquireLatestImage() } catch (e: Exception) {
                    Log.e(TAG, "acquireLatestImage failed", e); null
                } ?: return@setOnImageAvailableListener
                try {
                    analyze(image)
                } catch (e: Exception) {
                    Log.e(TAG, "Frame analysis failed", e)
                    overlay?.setStatus("ERREUR ANALYSE : " + e.javaClass.simpleName)
                    createNotification("Erreur analyse : " + (e.message ?: e.javaClass.simpleName))
                } finally { image.close() }
            }, workerHandler)

            running.set(true)
            display = projection!!.createVirtualDisplay(
                "DodgeAI-screen", width, height, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader!!.surface, null, workerHandler
            ) ?: throw IllegalStateException("VirtualDisplay non créé")

            getSharedPreferences("dodgeai_calibration", MODE_PRIVATE).edit().putBoolean("tracking_enabled", true).apply()
            overlay?.setStatus("CAPTURE ACTIVE • attente de la première image")
            createNotification("Capture active • attente de la première image")
            Log.i(TAG, "Capture started " + width + "x" + height + ", overlay=" + overlayOk)
        } catch (e: Exception) {
            Log.e(TAG, "Service startup failed", e)
            fail(e.javaClass.simpleName + ": " + (e.message ?: "erreur inconnue"))
        }
        return START_NOT_STICKY
    }

    private fun showOverlay(width: Int, height: Int): Boolean {
        if (Build.VERSION.SDK_INT >= 23 && !android.provider.Settings.canDrawOverlays(this)) {
            overlayError = "autorisation Android Afficher par-dessus les autres applications refusée"
            return false
        }
        return try {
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
            windowManager!!.addView(view, params)
            overlay = view
            true
        } catch (e: Exception) {
            Log.e(TAG, "Overlay addView failed", e)
            overlayError = e.javaClass.simpleName + ": " + (e.message ?: "addView refusé")
            overlay = null
            false
        }
    }

    private fun analyze(image: Image) {
        if (!running.get()) return
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        // Read using the plane's actual strides. This avoids copyPixelsFromBuffer()
        // failing on devices whose final row omits trailing padding bytes.
        val pixels = IntArray(image.width * image.height)
        for (y in 0 until image.height) {
            val rowStart = y * rowStride
            for (x in 0 until image.width) {
                val p = rowStart + x * pixelStride
                val r = buffer.get(p).toInt() and 0xff
                val g = buffer.get(p + 1).toInt() and 0xff
                val b = buffer.get(p + 2).toInt() and 0xff
                val a = buffer.get(p + 3).toInt() and 0xff
                pixels[y * image.width + x] = android.graphics.Color.argb(a, r, g, b)
            }
        }
        val bitmap = Bitmap.createBitmap(pixels, image.width, image.height, Bitmap.Config.ARGB_8888)
        try {
            val detections = detector?.detect(bitmap) ?: emptyList()
            val player = detections.filter { it.classId == TfliteDetector.PLAYER }.maxByOrNull { it.confidence }
            if (player != null) { playerX = player.centerX; playerY = player.centerY }
            val projectiles = detections.filter { it.classId == TfliteDetector.PROJECTILE }
            val boxes = FloatArray(detections.size * 6)
            for (i in detections.indices) {
                val d = detections[i]
                val p = i * 6
                boxes[p] = d.classId.toFloat()
                boxes[p + 1] = d.left
                boxes[p + 2] = d.top
                boxes[p + 3] = d.right
                boxes[p + 4] = d.bottom
                boxes[p + 5] = d.confidence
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
            val risk = advice.getOrElse(2) { 0f }.coerceIn(0f, 1f)
            val count = advice.getOrElse(3) { 0f }.toInt()
            frameCount++
            overlay?.update(
                advice.getOrElse(0) { 0f }, advice.getOrElse(1) { 0f }, risk, count,
                player != null, playerX, playerY, projectiles.size, boxes
            )
            if (frameCount == 1L || frameCount % 60L == 0L) {
                val msg = "Frames " + frameCount +
                    " • detections " + detections.size +
                    " • J:" + detections.count { it.classId == TfliteDetector.PLAYER } +
                    " A:" + detections.count { it.classId == TfliteDetector.TEAMMATE } +
                    " E:" + detections.count { it.classId == TfliteDetector.ENEMY } +
                    " T:" + projectiles.size
                Log.i(TAG, msg)
                createNotification(msg)
            }
        } finally { bitmap.recycle() }
    }

    private fun fail(message: String) {
        running.set(false)
        getSharedPreferences("dodgeai_calibration", MODE_PRIVATE).edit().putBoolean("tracking_enabled", false).apply()
        overlay?.setStatus("ÉCHEC : " + message.take(90))
        createNotification("ÉCHEC : " + message.take(120))
    }

    private fun createNotification(message: String) {
        val channel = "dodgeai_capture"
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(channel, "DodgeAI capture", NotificationManager.IMPORTANCE_LOW))
        }
        val notification = if (Build.VERSION.SDK_INT >= 26)
            Notification.Builder(this, channel).setContentTitle("DodgeAI")
                .setContentText(message.take(180)).setSmallIcon(android.R.drawable.ic_menu_compass).build()
        else Notification.Builder(this).setContentTitle("DodgeAI")
            .setContentText(message.take(180)).setSmallIcon(android.R.drawable.ic_menu_compass).build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(7, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else startForeground(7, notification)
    }

    override fun onDestroy() {
        running.set(false)
        getSharedPreferences("dodgeai_calibration", MODE_PRIVATE).edit().putBoolean("tracking_enabled", false).apply()
        try { overlay?.let { windowManager?.removeView(it) } } catch (e: Exception) { Log.w(TAG, "removeView", e) }
        overlay = null
        display?.release()
        reader?.close()
        projection?.stop()
        detector?.close()
        worker?.quitSafely()
        NativeEngine.reset()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}