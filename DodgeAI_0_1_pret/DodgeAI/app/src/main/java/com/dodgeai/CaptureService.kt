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
import java.util.concurrent.atomic.AtomicInteger

class CaptureService : Service() {
    companion object {
        const val ACTION_ANALYSIS = "com.dodgeai.ANALYSIS"
        const val ACTION_HIDE_OVERLAY_FOR_CAPTURE = "com.dodgeai.HIDE_OVERLAY_FOR_CAPTURE"
        const val ACTION_SHOW_OVERLAY_AFTER_CAPTURE = "com.dodgeai.SHOW_OVERLAY_AFTER_CAPTURE"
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
        const val EXTRA_CLOUD_STATUS = "cloudStatus"
    }

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var captureWidth = 0
    private var captureHeight = 0
    private var captureDensityDpi = 0
    private var displayManager: DisplayManager? = null
    private var workerThread: HandlerThread? = null
    private var worker: Handler? = null
    private val running = AtomicBoolean(false)
    private val captureGeneration = AtomicInteger(0)
    private var lastNs = 0L
    private var lastBroadcastNs = 0L
    private var lastVisionNs = 0L
    private var lastDetections = FloatArray(0)
    private var visionDetector: VisionDetector? = null
    private val cloudInFlight = AtomicBoolean(false)
    @Volatile private var cloudReady = false
    @Volatile private var cloudDetections = FloatArray(0)
    @Volatile private var lastCloudSuccessNs = 0L
    @Volatile private var cloudStatus = "Initialisation du workflow Roboflow…"
    private var lastCloudNs = 0L
    @Volatile private var awaitingCleanCapture = false
    @Volatile private var cleanCaptureCountdown = 0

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

        displayManager = getSystemService(DISPLAY_SERVICE) as DisplayManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        captureWidth = metrics.widthPixels
        captureHeight = metrics.heightPixels
        captureDensityDpi = metrics.densityDpi
        reader = createImageReader(captureWidth, captureHeight)
        display = activeProjection.createVirtualDisplay(
            "DodgeAI-screen", captureWidth, captureHeight, captureDensityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader?.surface, null, worker
        )
        displayManager?.registerDisplayListener(displayListener, worker)
        running.set(true)
        return START_NOT_STICKY
    }

    private fun createImageReader(width: Int, height: Int): ImageReader {
        return ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3).also { source ->
            source.setOnImageAvailableListener({ available ->
                val image = available.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    analyze(image)
                } catch (_: Exception) {
                    // A bad frame must not terminate the capture service.
                } finally {
                    image.close()
                }
            }, worker)
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != android.view.Display.DEFAULT_DISPLAY) return
            worker?.post { refreshCaptureGeometry() }
        }
    }

    private fun refreshCaptureGeometry() {
        if (!running.get()) return
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        val newWidth = metrics.widthPixels
        val newHeight = metrics.heightPixels
        val newDensity = metrics.densityDpi
        if (newWidth <= 0 || newHeight <= 0) return
        if (newWidth == captureWidth && newHeight == captureHeight && newDensity == captureDensityDpi) return

        // Resize MediaProjection when the device rotates; VirtualDisplay otherwise
        // retains the initial dimensions and produces misaligned overlay coordinates.
        captureGeneration.incrementAndGet()
        val replacement = createImageReader(newWidth, newHeight)
        val previous = reader
        reader = replacement
        captureWidth = newWidth
        captureHeight = newHeight
        captureDensityDpi = newDensity
        display?.resize(newWidth, newHeight, newDensity)
        display?.setSurface(replacement.surface)
        previous?.setOnImageAvailableListener(null, null)
        previous?.close()
        cloudReady = false
        cloudDetections = FloatArray(0)
        cloudStatus = "Orientation écran mise à jour : ${newWidth}×${newHeight}."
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
        if (awaitingCleanCapture) {
            if (cleanCaptureCountdown > 0) {
                cleanCaptureCountdown--
            } else {
                // The overlay has been hidden for three frames. Use a clean game
                // frame so Roboflow never learns from its own drawn rectangles.
                awaitingCleanCapture = false
                scheduleRoboflow(bytes, image.width, image.height, plane.rowStride, plane.pixelStride)
                sendBroadcast(Intent(ACTION_SHOW_OVERLAY_AFTER_CAPTURE).setPackage(packageName))
            }
        } else if (now - lastCloudNs >= 900_000_000L && !cloudInFlight.get()) {
            lastCloudNs = now
            val keyConfigured = getSharedPreferences("dodgeai_private", MODE_PRIVATE)
                .getString("roboflow_key", "").orEmpty().isNotBlank()
            if (keyConfigured) {
                awaitingCleanCapture = true
                cleanCaptureCountdown = 3
                sendBroadcast(Intent(ACTION_HIDE_OVERLAY_FOR_CAPTURE).setPackage(packageName))
            } else {
                cloudReady = false
                cloudStatus = "Clé API Roboflow manquante : ouvre Configurer la clé API."
            }
        }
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
        // Never keep drawing an old cloud result over a moving game scene.
        // Expire cloud boxes after 1.8 s; the API is asynchronous and may lag.
        if (cloudReady && now - lastCloudSuccessNs > 1_800_000_000L) {
            cloudReady = false
            cloudDetections = FloatArray(0)
            cloudStatus = "Détection expirée : attente d'une nouvelle réponse Roboflow."
        }
        val cloudActive = cloudReady
        detections = if (cloudActive) cloudDetections else lastDetections
        if (now - lastBroadcastNs >= 100_000_000L) {
            lastBroadcastNs = now
            val count = if (result.isNotEmpty()) result[0].toInt().coerceIn(0, 70) else 0
            val packed = if (result.size > 1) result.copyOfRange(1, minOf(result.size, 1 + count * 6)) else FloatArray(0)
            sendBroadcast(Intent(ACTION_ANALYSIS).setPackage(packageName).apply {
                putExtra(EXTRA_PROJECTILES, count)
                putExtra(EXTRA_THREAT, 0f)
                putExtra(EXTRA_PLAYER_FOUND, false)
                putExtra(EXTRA_OCR_TEXT, if (cloudActive) "Workflow Roboflow actif" else if (detector?.isReady == true) "Modèle TFLite actif" else "Roboflow/TFLite indisponible — suivi mouvement")
                putExtra(EXTRA_PLAYERS, packed)
                putExtra(EXTRA_DETECTIONS, detections)
                putExtra(EXTRA_VISION_READY, cloudActive || detector?.isReady == true)
                putExtra(EXTRA_CAPTURE_WIDTH, image.width)
                putExtra(EXTRA_CAPTURE_HEIGHT, image.height)
                putExtra(EXTRA_CLOUD_STATUS, cloudStatus)
            })
        }
    }


    private fun scheduleRoboflow(bytes: ByteArray, width: Int, height: Int, rowStride: Int, pixelStride: Int) {
        val requestGeneration = captureGeneration.get()
        val key = getSharedPreferences("dodgeai_private", MODE_PRIVATE).getString("roboflow_key", "").orEmpty()
        if (key.isBlank()) {
            cloudReady = false
            cloudStatus = "Clé API Roboflow manquante : ouvre Configurer la clé API."
            return
        }
        if (!cloudInFlight.compareAndSet(false, true)) return
        try {
            val pixels = IntArray(width * height)
            for (y in 0 until height) {
                val row = y * rowStride
                for (x in 0 until width) {
                    val k = row + x * pixelStride
                    val r = bytes[k].toInt() and 255
                    val g = bytes[k + 1].toInt() and 255
                    val b = bytes[k + 2].toInt() and 255
                    val a = bytes[k + 3].toInt() and 255
                    pixels[y * width + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            val fullBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            fullBitmap.setPixels(pixels, 0, width, 0, 0, width, height)
            // Limit upload size to reduce mobile data, memory pressure and workflow latency.
            val maxSide = 960
            val ratio = minOf(1f, maxSide.toFloat() / maxOf(width, height))
            val requestBitmap = if (ratio < 1f) {
                Bitmap.createScaledBitmap(
                    fullBitmap,
                    (width * ratio).toInt().coerceAtLeast(1),
                    (height * ratio).toInt().coerceAtLeast(1),
                    true
                ).also { fullBitmap.recycle() }
            } else fullBitmap
            Thread {
                try {
                    val raw = RoboflowWorkflowClient.detect(requestBitmap, key)
                    if (!running.get() || requestGeneration != captureGeneration.get()) return@Thread
                    val normalized = FloatArray(raw.size)
                    var i = 0
                    while (i + 5 < raw.size) {
                        val isNormalized = raw[i] in 0f..1f && raw[i + 1] in 0f..1f &&
                            raw[i + 2] in 0f..1f && raw[i + 3] in 0f..1f
                        normalized[i] = if (isNormalized) raw[i] else raw[i] / requestBitmap.width
                        normalized[i + 1] = if (isNormalized) raw[i + 1] else raw[i + 1] / requestBitmap.height
                        normalized[i + 2] = if (isNormalized) raw[i + 2] else raw[i + 2] / requestBitmap.width
                        normalized[i + 3] = if (isNormalized) raw[i + 3] else raw[i + 3] / requestBitmap.height
                        normalized[i + 4] = raw[i + 4]
                        normalized[i + 5] = raw[i + 5]
                        i += 6
                    }
                    // Validate every normalized rectangle before publishing it.
                    val valid = ArrayList<Float>(normalized.size)
                    var j = 0
                    while (j + 5 < normalized.size) {
                        val x = normalized[j]
                        val y = normalized[j + 1]
                        val w = normalized[j + 2]
                        val h = normalized[j + 3]
                        if (x.isFinite() && y.isFinite() && w.isFinite() && h.isFinite() &&
                            x in 0f..1f && y in 0f..1f && w in 0.001f..1f && h in 0.001f..1f &&
                            x - w / 2f >= -0.02f && y - h / 2f >= -0.02f &&
                            x + w / 2f <= 1.02f && y + h / 2f <= 1.02f) {
                            for (k in 0..5) valid.add(normalized[j + k])
                        }
                        j += 6
                    }
                    if (!running.get() || requestGeneration != captureGeneration.get()) return@Thread
                    cloudDetections = valid.toFloatArray()
                    lastCloudSuccessNs = System.nanoTime()
                    cloudReady = true
                    cloudStatus = if (valid.isEmpty()) "Roboflow connecté : aucune cible dans cette image." else "Roboflow connecté : ${valid.size / 6} objet(s) détecté(s)."
                } catch (e: Exception) {
                    if (requestGeneration == captureGeneration.get() && running.get()) {
                        cloudReady = false
                        cloudDetections = FloatArray(0)
                    val detail = (e.message ?: e.javaClass.simpleName)
                        .replace(Regex("(?i)(bearer\\s+)[^\\s]+"), "$1[masqué]").take(150)
                        cloudStatus = "Erreur Roboflow : $detail"
                    }
                } finally {
                    requestBitmap.recycle()
                    cloudInFlight.set(false)
                }
            }.start()
        } catch (e: Exception) {
            cloudStatus = "Erreur préparation image : ${(e.message ?: e.javaClass.simpleName).take(120)}"
            cloudInFlight.set(false)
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
        awaitingCleanCapture = false
        sendBroadcast(Intent(ACTION_SHOW_OVERLAY_AFTER_CAPTURE).setPackage(packageName))
        displayManager?.unregisterDisplayListener(displayListener)
        displayManager = null
        reader?.setOnImageAvailableListener(null, null)
        display?.release()
        reader?.close()
        projection?.stop()
        NativeEngine.reset()
        visionDetector?.close()
        visionDetector = null
        lastDetections = FloatArray(0)
        cloudDetections = FloatArray(0)
        cloudReady = false
        lastCloudSuccessNs = 0L
        workerThread?.quitSafely()
        workerThread = null
        worker = null
        captureWidth = 0
        captureHeight = 0
        captureDensityDpi = 0
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
