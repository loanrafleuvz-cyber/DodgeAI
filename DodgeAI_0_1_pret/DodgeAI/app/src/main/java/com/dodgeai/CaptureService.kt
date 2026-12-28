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
import android.view.WindowManager
import java.util.concurrent.atomic.AtomicBoolean

class CaptureService : Service() {
    companion object {
        const val ACTION_ANALYSIS = "com.dodgeai.ANALYSIS"
        const val EXTRA_PROJECTILES = "projectiles"
        const val EXTRA_THREAT = "threat"
        const val EXTRA_DODGE_X = "dodgeX"
        const val EXTRA_DODGE_Y = "dodgeY"
        const val EXTRA_PLAYER_FOUND = "playerFound"
        const val EXTRA_PLAYER_X = "playerX"
        const val EXTRA_PLAYER_Y = "playerY"
        const val EXTRA_OCR_TEXT = "ocrText"
        const val EXTRA_PLAYERS = "players"
        const val EXTRA_DETECTIONS = "detections"
        const val EXTRA_VISION_READY = "visionReady"
        const val EXTRA_CAPTURE_WIDTH = "captureWidth"
        const val EXTRA_CAPTURE_HEIGHT = "captureHeight"
    }

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var workerThread: HandlerThread? = null
    private var worker: Handler? = null
    private val running = AtomicBoolean(false)
    private var lastNs = 0L
    private var lastBroadcastNs = 0L
    private var lastVisionNs = 0L
    private var lastDetections = FloatArray(0)
    private var visionDetector: VisionDetector? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (running.get()) return START_NOT_STICKY
        val code = intent?.getIntExtra("resultCode", 0) ?: 0
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>("projectionData")
            ?: run { stopSelf(); return START_NOT_STICKY }

        createNotification()
        visionDetector = VisionDetector(this)
        workerThread = HandlerThread("DodgeAI-FrameWorker").also { it.start() }
        worker = Handler(workerThread!!.looper)

        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = manager.getMediaProjection(code, data)
        val activeProjection = projection ?: run { stopSelf(); return START_NOT_STICKY }

        activeProjection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, worker)

        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        reader?.setOnImageAvailableListener({ source ->
            val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                analyze(image)
            } catch (_: Exception) {
                // A bad frame must not terminate the capture service.
            } finally {
                image.close()
            }
        }, worker)

        display = activeProjection.createVirtualDisplay(
            "DodgeAI-screen", width, height, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader?.surface, null, worker
        )
        running.set(true)
        return START_NOT_STICKY
    }

    private fun analyze(image: Image) {
        if (!running.get()) return
        val plane = image.planes[0]
        val buffer = plane.buffer
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)

        val now = System.nanoTime()
        val dt = if (lastNs == 0L) 1f / 30f
            else ((now - lastNs) / 1e9).toFloat().coerceIn(0.005f, 0.12f)
        lastNs = now
        val result = NativeEngine.processRgba(
            bytes, image.width, image.height, plane.rowStride,
            -1f, -1f, 0f, 0f, dt
        )
        var detections = FloatArray(0)
        val detector = visionDetector
        if (detector?.isReady == true && now - lastVisionNs >= 180_000_000L) {
            lastVisionNs = now
            val pixels = IntArray(image.width * image.height)
            val pixelStride = plane.pixelStride
            for (y in 0 until image.height) {
                val row = y * plane.rowStride
                for (x in 0 until image.width) {
                    val k = row + x * pixelStride
                    val r = bytes[k].toInt() and 255
                    val g = bytes[k + 1].toInt() and 255
                    val b = bytes[k + 2].toInt() and 255
                    val a = bytes[k + 3].toInt() and 255
                    pixels[y * image.width + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            val bitmap = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
            bitmap.setPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
            lastDetections = detector.detect(bitmap).flatMap {
                listOf(it.x, it.y, it.w, it.h, it.classId.toFloat(), it.confidence)
            }.toFloatArray()
            bitmap.recycle()
        }
        detections = lastDetections
        if (now - lastBroadcastNs >= 100_000_000L) {
            lastBroadcastNs = now
            val count = if (result.isNotEmpty()) result[0].toInt().coerceIn(0, 70) else 0
            val packed = if (result.size > 1) result.copyOfRange(1, minOf(result.size, 1 + count * 6)) else FloatArray(0)
            sendBroadcast(Intent(ACTION_ANALYSIS).setPackage(packageName).apply {
                putExtra(EXTRA_PROJECTILES, count)
                putExtra(EXTRA_THREAT, 0f)
                putExtra(EXTRA_PLAYER_FOUND, false)
                putExtra(EXTRA_OCR_TEXT, if (detector?.isReady == true) "Détection IA active" else "Modèle IA absent — suivi mouvement")
                putExtra(EXTRA_PLAYERS, packed)
                putExtra(EXTRA_DETECTIONS, detections)
                putExtra(EXTRA_VISION_READY, detector?.isReady == true)
                putExtra(EXTRA_CAPTURE_WIDTH, image.width)
                putExtra(EXTRA_CAPTURE_HEIGHT, image.height)
            })
        }
    }

    private fun createNotification() {
        val channel = "dodgeai_capture"
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(channel, "DodgeAI capture", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, channel)
                .setContentTitle("DodgeAI")
                .setContentText("Analyse des mouvements à l'écran")
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("DodgeAI")
                .setContentText("Analyse d'écran et recherche du pseudo vert")
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .build()
        }
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(7, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(7, notification)
        }
    }

    override fun onDestroy() {
        running.set(false)
        reader?.setOnImageAvailableListener(null, null)
        display?.release()
        reader?.close()
        projection?.stop()
        NativeEngine.reset()
        visionDetector?.close()
        visionDetector = null
        lastDetections = FloatArray(0)
        workerThread?.quitSafely()
        workerThread = null
        worker = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
