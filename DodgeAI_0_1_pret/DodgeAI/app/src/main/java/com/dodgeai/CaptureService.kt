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
        const val EXTRA_PLAYERS = "players"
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
    private data class PlayerTrack(
        val id: Int, var x: Float, var y: Float, var w: Float, var h: Float,
        var team: Int, var vx: Float = 0f, var vy: Float = 0f, var lastSeenNs: Long = 0L
    )
    private val playerTracks = mutableListOf<PlayerTrack>()
    private var nextPlayerId = 1
    @Volatile private var packedPlayers = FloatArray(0)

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

    // 1 = local player (green), 2 = ally (blue), 3 = opponent (red).
    private fun classifyTeam(bitmap: Bitmap, box: android.graphics.Rect): Int {
        val left = box.left.coerceIn(0, bitmap.width - 1)
        val right = box.right.coerceIn(left + 1, bitmap.width)
        val top = box.top.coerceIn(0, bitmap.height - 1)
        val bottom = box.bottom.coerceIn(top + 1, bitmap.height)
        val hsv = FloatArray(3)
        val votes = IntArray(4)
        val sx = maxOf(1, (right - left) / 48)
        val sy = maxOf(1, (bottom - top) / 12)
        for (y in top until bottom step sy) for (x in left until right step sx) {
            Color.colorToHSV(bitmap.getPixel(x, y), hsv)
            if (hsv[1] < 0.28f || hsv[2] < 0.25f) continue
            val hue = hsv[0]
            val team = when {
                hue in 75f..165f -> 1
                hue in 185f..265f -> 2
                hue <= 18f || hue >= 340f -> 3
                else -> 0
            }
            if (team != 0) votes[team]++
        }
        val best = (1..3).maxByOrNull { votes[it] } ?: 0
        val total = votes.sum()
        return if (best != 0 && votes[best] >= 3 && votes[best] >= total * 0.42f) best else 0
    }

    private fun updatePlayerTracks(bitmap: Bitmap, result: com.google.mlkit.vision.text.Text) {
        val now = System.nanoTime()
        val detections = mutableListOf<PlayerTrack>()
        for (block in result.textBlocks) for (line in block.lines) {
            val box = line.boundingBox ?: continue
            if (box.width() < 12 || box.height() < 7 || box.width() > bitmap.width * 0.45f) continue
            val team = classifyTeam(bitmap, box)
            if (team == 0) continue
            val cx = (box.left + box.right) * 0.5f / bitmap.width
            val cy = (box.bottom + box.height() * 1.65f) / bitmap.height
            val bw = (box.width() * 1.75f / bitmap.width).coerceIn(0.018f, 0.16f)
            val bh = (box.height() * 3.2f / bitmap.height).coerceIn(0.035f, 0.18f)
            detections.add(PlayerTrack(-1, cx.coerceIn(0f,1f), cy.coerceIn(0f,1f), bw, bh, team, lastSeenNs=now))
        }
        synchronized(playerTracks) {
            val used = mutableSetOf<Int>()
            for (d in detections) {
                var best: PlayerTrack? = null
                var bestDistance = 0.14f
                for (t in playerTracks) {
                    if (t.id in used || t.team != d.team) continue
                    val dt = ((now - t.lastSeenNs) / 1e9).toFloat().coerceIn(0.03f, 1f)
                    val distance = kotlin.math.hypot(d.x - (t.x + t.vx * dt), d.y - (t.y + t.vy * dt))
                    if (distance < bestDistance) { bestDistance = distance; best = t }
                }
                if (best == null) {
                    val created = d.copy(id = nextPlayerId++)
                    playerTracks.add(created)
                    used.add(created.id)
                } else {
                    val dt = ((now - best.lastSeenNs) / 1e9).toFloat().coerceIn(0.03f, 1f)
                    best.vx = 0.55f * best.vx + 0.45f * ((d.x - best.x) / dt)
                    best.vy = 0.55f * best.vy + 0.45f * ((d.y - best.y) / dt)
                    best.x = d.x; best.y = d.y; best.w = d.w; best.h = d.h
                    best.lastSeenNs = now
                    used.add(best.id)
                }
            }
            playerTracks.removeAll { now - it.lastSeenNs > 1_100_000_000L }
            packedPlayers = playerTracks.flatMap { listOf(it.x,it.y,it.w,it.h,it.team.toFloat(),it.id.toFloat()) }.toFloatArray()
            val local = playerTracks.firstOrNull { it.team == 1 }
            playerFound = local != null
            playerX = local?.x ?: -1f
            playerY = local?.y ?: -1f
        }
    }

    private fun detectPlayerTags(image: Image, now: Long) {
        if (now - lastOcrNs < 350_000_000L) return
        lastOcrNs = now
        val bitmap = imageToBitmap(image)
        recognizer.process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { result ->
                lastOcrText = result.text.replace("\\s+".toRegex(), " ").trim()
                    .take(120).ifBlank { "Aucun texte détecté" }
                updatePlayerTracks(bitmap, result)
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
        detectPlayerTags(image, now)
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
                putExtra(EXTRA_PLAYERS, packedPlayers)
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
