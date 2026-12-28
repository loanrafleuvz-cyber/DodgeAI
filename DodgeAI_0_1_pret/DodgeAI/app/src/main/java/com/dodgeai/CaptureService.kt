package com.dodgeai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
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
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.text.Normalizer
import java.util.Locale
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
    }

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var workerThread: HandlerThread? = null
    private var worker: Handler? = null
    private val running = AtomicBoolean(false)
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    @Volatile private var playerX = -1f
    @Volatile private var playerY = -1f
    @Volatile private var playerFound = false
    @Volatile private var lastOcrText = "En attente de la première lecture OCR"
    private var lastNs = 0L
    private var lastOcrNs = 0L
    private var lastBroadcastNs = 0L

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (running.get()) return START_NOT_STICKY
        val code = intent?.getIntExtra("resultCode", 0) ?: 0
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>("projectionData")
            ?: run { stopSelf(); return START_NOT_STICKY }

        createNotification()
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

    private fun imageToBitmap(image: Image): Bitmap {
        val plane = image.planes[0]
        val buffer = plane.buffer.duplicate()
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val pixels = IntArray(image.width * image.height)
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                val offset = y * rowStride + x * pixelStride
                val r = buffer.get(offset).toInt() and 0xff
                val g = buffer.get(offset + 1).toInt() and 0xff
                val b = buffer.get(offset + 2).toInt() and 0xff
                val a = buffer.get(offset + 3).toInt() and 0xff
                pixels[y * image.width + x] = Color.argb(a, r, g, b)
            }
        }
        return Bitmap.createBitmap(pixels, image.width, image.height, Bitmap.Config.ARGB_8888)
    }

    private fun normalizedTag(text: String): String {
        val plain = Normalizer.normalize(text, Normalizer.Form.NFD)
            .replace("\\p{Mn}+".toRegex(), "")
            .lowercase(Locale.ROOT)
            .replace("[^a-z0-9]".toRegex(), "")
        return plain
    }

    private fun isGreenTag(bitmap: Bitmap, box: android.graphics.Rect): Boolean {
        val left = box.left.coerceIn(0, bitmap.width - 1)
        val right = box.right.coerceIn(left + 1, bitmap.width)
        val top = box.top.coerceIn(0, bitmap.height - 1)
        val bottom = box.bottom.coerceIn(top + 1, bitmap.height)
        var green = 0
        var colored = 0
        val strideX = maxOf(1, (right - left) / 80)
        val strideY = maxOf(1, (bottom - top) / 12)
        for (y in top until bottom step strideY) {
            for (x in left until right step strideX) {
                val c = bitmap.getPixel(x, y)
                val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
                if (maxOf(r, g, b) > 90) {
                    colored++
                    if (g > r * 1.18f && g > b * 1.12f && g > 95) green++
                }
            }
        }
        return colored > 0 && green.toFloat() / colored >= 0.12f
    }

    private fun detectPlayerTag(image: Image, now: Long) {
        if (now - lastOcrNs < 350_000_000L) return
        lastOcrNs = now
        val bitmap = imageToBitmap(image)
        recognizer.process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { result ->
                lastOcrText = result.text.replace("\\s+".toRegex(), " ").trim()
                    .take(120).ifBlank { "Aucun texte détecté" }
                var foundX = -1f
                var foundY = -1f
                for (block in result.textBlocks) {
                    for (line in block.lines) {
                        val normalized = normalizedTag(line.text)
                        // The player's tag is the anchor: do not reject it based on
                        // font color, outline, glow, or anti-aliasing.
                        if (normalized.contains("fsastral") && line.boundingBox != null) {
                            val box = line.boundingBox!!
                            foundX = ((box.left + box.right) * 0.5f / bitmap.width).coerceIn(0f, 1f)
                            // The player avatar is expected just below its floating name.
                            foundY = (box.bottom.toFloat() / bitmap.height + 0.045f).coerceIn(0f, 1f)
                            break
                        }
                    }
                    if (foundX >= 0f) break
                }
                if (foundX >= 0f && foundY >= 0f) {
                    playerX = foundX
                    playerY = foundY
                    playerFound = true
                }
            }
            .addOnCompleteListener { bitmap.recycle() }
    }

    private fun analyze(image: Image) {
        if (!running.get()) return
        val plane = image.planes[0]
        val buffer = plane.buffer
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)

        val now = System.nanoTime()
        detectPlayerTag(image, now)
        val dt = if (lastNs == 0L) 1f / 30f
            else ((now - lastNs) / 1e9).toFloat().coerceIn(0.005f, 0.1f)
        lastNs = now

        val result = NativeEngine.processRgba(
            bytes, image.width, image.height, plane.rowStride,
            playerX, playerY, 0f, 0f, dt
        )
        if (result.size >= 4 && now - lastBroadcastNs >= 250_000_000L) {
            lastBroadcastNs = now
            sendBroadcast(Intent(ACTION_ANALYSIS).setPackage(packageName).apply {
                putExtra(EXTRA_DODGE_X, result[0])
                putExtra(EXTRA_DODGE_Y, result[1])
                putExtra(EXTRA_THREAT, result[2])
                putExtra(EXTRA_PROJECTILES, result[3].toInt())
                putExtra(EXTRA_PLAYER_FOUND, playerFound)
                putExtra(EXTRA_PLAYER_X, if (playerFound) playerX else -1f)
                putExtra(EXTRA_PLAYER_Y, if (playerFound) playerY else -1f)
                putExtra(EXTRA_OCR_TEXT, lastOcrText)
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
                .setContentText("Analyse d'écran et recherche du pseudo vert")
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
        recognizer.close()
        workerThread?.quitSafely()
        workerThread = null
        worker = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
