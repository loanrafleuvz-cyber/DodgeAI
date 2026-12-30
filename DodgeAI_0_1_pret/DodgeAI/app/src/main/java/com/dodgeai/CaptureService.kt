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
    private val detectionTracker = DetectionTracker()
    @Volatile private var cloudStatus = "Initialisation du workflow Roboflow…"
    private var lastCloudNs = 0L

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
        detectionTracker.reset()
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
        // Le modèle local est prioritaire : dès que l'asset TFLite est présent,
        // aucune requête cloud n'est envoyée pendant la partie.
        val detector = visionDetector
        val localModelReady = detector?.isReady == true
        // Roboflow ne sert que de solution de secours tant que le modèle local
        // n'est pas installé. L'overlay reste visible pendant les captures.
        if (!localModelReady && now - lastCloudNs >= 900_000_000L && !cloudInFlight.get()) {
            lastCloudNs = now
            val keyConfigured = getSharedPreferences("dodgeai_private", MODE_PRIVATE)
                .getString("roboflow_key", "").orEmpty().isNotBlank()
            if (keyConfigured) {
                scheduleRoboflow(bytes, image.width, image.height, plane.rowStride, plane.pixelStride, now)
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
        if (localModelReady && now - lastVisionNs >= 180_000_000L) {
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
        // Recompute tracked boxes on every captured frame (about 30-60 fps):
        // match identities, smooth movement and briefly predict between cloud replies.
        val trackedDetections = detectionTracker.snapshot(now)
        val cloudActive = trackedDetections.isNotEmpty()
        // Ne jamais laisser une réponse cloud lente remplacer les boîtes du
        // modèle embarqué. En mode local, le dernier résultat TFLite reste affiché
        // jusqu'à la prochaine inférence locale.
        detections = if (localModelReady) lastDetections else if (cloudActive) trackedDetections else lastDetections
        cloudReady = cloudActive
        if (now - lastBroadcastNs >= 100_000_000L) {
            lastBroadcastNs = now
            val count = if (result.isNotEmpty()) result[0].toInt().coerceIn(0, 70) else 0
            val packed = if (result.size > 1) result.copyOfRange(1, minOf(result.size, 1 + count * 6)) else FloatArray(0)
            sendBroadcast(Intent(ACTION_ANALYSIS).setPackage(packageName).apply {
                putExtra(EXTRA_PROJECTILES, count)
                putExtra(EXTRA_THREAT, 0f)
                putExtra(EXTRA_PLAYER_FOUND, false)
                putExtra(EXTRA_OCR_TEXT, if (localModelReady) "Détection TFLite locale active" else if (cloudActive) "Workflow Roboflow actif (secours)" else "Modèle local absent — attente Roboflow")
                putExtra(EXTRA_PLAYERS, packed)
                putExtra(EXTRA_DETECTIONS, detections)
                putExtra(EXTRA_VISION_READY, localModelReady || cloudActive)
                putExtra(EXTRA_CAPTURE_WIDTH, image.width)
                putExtra(EXTRA_CAPTURE_HEIGHT, image.height)
                putExtra(EXTRA_CLOUD_STATUS, if (localModelReady) "Mode local : aucune attente réseau pendant la partie." else cloudStatus)
            })
        }
    }


    private fun scheduleRoboflow(
        bytes: ByteArray, width: Int, height: Int, rowStride: Int, pixelStride: Int,
        capturedAtNs: Long
    ) {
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
                    // Timestamp the boxes at capture time, not response time. This
                    // lets the tracker compensate for network latency with motion prediction.
                    detectionTracker.update(valid.toFloatArray(), capturedAtNs)
                    cloudReady = valid.isNotEmpty()
                    cloudStatus = if (valid.isEmpty()) "Roboflow connecté : aucune cible dans cette image." else "Roboflow connecté : ${valid.size / 6} objet(s), suivi interpolé actif."
                } catch (e: Exception) {
                    if (requestGeneration == captureGeneration.get() && running.get()) {
                        // Keep recently tracked boxes alive through a transient API
                        // error; the tracker expires them safely by age.
                        cloudReady = detectionTracker.snapshot(System.nanoTime()).isNotEmpty()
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
        detectionTracker.reset()
        cloudReady = false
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


/**
 * Associates Roboflow detections between asynchronous frames and predicts their
 * positions between replies. Coordinates are normalized screen-center xywh,
 * followed by class id and confidence (six floats per detection).
 */
private class DetectionTracker {
    private data class Track(
        var x: Float, var y: Float, var w: Float, var h: Float,
        val classId: Int, var confidence: Float,
        var vx: Float, var vy: Float, var lastSeenNs: Long
    )

    private val tracks = ArrayList<Track>()
    private val maxAgeNs = 1_350_000_000L
    private val maxPredictionSeconds = 0.35f
    private val maxPredictionDistance = 0.12f

    @Synchronized
    fun update(detections: FloatArray, capturedAtNs: Long) {
        val matched = HashSet<Int>()
        var i = 0
        while (i + 5 < detections.size) {
            val x = detections[i]
            val y = detections[i + 1]
            val w = detections[i + 2]
            val h = detections[i + 3]
            val classId = detections[i + 4].toInt()
            val confidence = detections[i + 5]
            if (!x.isFinite() || !y.isFinite() || !w.isFinite() || !h.isFinite() ||
                w <= 0f || h <= 0f) {
                i += 6
                continue
            }

            var bestIndex = -1
            var bestScore = Float.MAX_VALUE
            for (index in tracks.indices) {
                if (index in matched) continue
                val track = tracks[index]
                if (track.classId != classId || capturedAtNs - track.lastSeenNs > maxAgeNs) continue
                val elapsed = ((capturedAtNs - track.lastSeenNs).coerceAtLeast(1L) / 1e9).toFloat()
                val predictedX = track.x + track.vx * elapsed.coerceAtMost(maxPredictionSeconds)
                val predictedY = track.y + track.vy * elapsed.coerceAtMost(maxPredictionSeconds)
                val dx = x - predictedX
                val dy = y - predictedY
                val gate = (maxOf(w, h, track.w, track.h) * 1.6f + elapsed * 0.08f).coerceIn(0.055f, 0.22f)
                val distance = kotlin.math.sqrt(dx * dx + dy * dy)
                val score = distance / gate
                if (score < 1f && score < bestScore) {
                    bestScore = score
                    bestIndex = index
                }
            }

            if (bestIndex >= 0) {
                val track = tracks[bestIndex]
                val elapsed = ((capturedAtNs - track.lastSeenNs).coerceAtLeast(1L) / 1e9)
                    .toFloat().coerceIn(0.08f, 2f)
                val measuredVx = ((x - track.x) / elapsed).coerceIn(-1.5f, 1.5f)
                val measuredVy = ((y - track.y) / elapsed).coerceIn(-1.5f, 1.5f)
                track.vx = track.vx * 0.45f + measuredVx * 0.55f
                track.vy = track.vy * 0.45f + measuredVy * 0.55f
                track.x = track.x * 0.25f + x * 0.75f
                track.y = track.y * 0.25f + y * 0.75f
                track.w = track.w * 0.35f + w * 0.65f
                track.h = track.h * 0.35f + h * 0.65f
                track.confidence = confidence
                track.lastSeenNs = capturedAtNs
                matched.add(bestIndex)
            } else {
                tracks.add(Track(x, y, w, h, classId, confidence, 0f, 0f, capturedAtNs))
                matched.add(tracks.lastIndex)
            }
            i += 6
        }
        tracks.removeAll { capturedAtNs - it.lastSeenNs > maxAgeNs }
    }

    @Synchronized
    fun snapshot(nowNs: Long): FloatArray {
        tracks.removeAll { nowNs - it.lastSeenNs > maxAgeNs }
        val result = ArrayList<Float>(tracks.size * 6)
        for (track in tracks) {
            val ageSeconds = ((nowNs - track.lastSeenNs).coerceAtLeast(0L) / 1e9)
                .toFloat().coerceAtMost(maxPredictionSeconds)
            var dx = track.vx * ageSeconds
            var dy = track.vy * ageSeconds
            val distance = kotlin.math.sqrt(dx * dx + dy * dy)
            if (distance > maxPredictionDistance) {
                val factor = maxPredictionDistance / distance
                dx *= factor
                dy *= factor
            }
            val x = (track.x + dx).coerceIn(0.001f, 0.999f)
            val y = (track.y + dy).coerceIn(0.001f, 0.999f)
            result.add(x); result.add(y); result.add(track.w); result.add(track.h)
            result.add(track.classId.toFloat()); result.add(track.confidence)
        }
        return result.toFloatArray()
    }

    @Synchronized
    fun reset() {
        tracks.clear()
    }
}
