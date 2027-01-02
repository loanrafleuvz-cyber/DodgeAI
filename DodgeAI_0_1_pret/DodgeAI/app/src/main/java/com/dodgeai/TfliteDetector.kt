package com.dodgeai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** YOLO float32 TFLite decoder for the six DodgeAI classes. */
class TfliteDetector(context: Context) : Closeable {
    data class Detection(val classId: Int, val label: String, val confidence: Float,
                         val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val centerX get() = (left + right) * 0.5f
        val centerY get() = (top + bottom) * 0.5f
    }
    companion object {
        const val PLAYER = 0
        const val TEAMMATE = 1
        const val ENEMY = 2
        const val PROJECTILE = 3
        const val WALL = 4
        const val OBJECTIVE = 5
        val LABELS = listOf("player", "teammate", "enemy", "projectile", "wall", "objective")
        const val SIZE = 640
    }
    private val interpreter: Interpreter
    private val outputShape: IntArray
    private val inputShape: IntArray
    private val inputBuffer = ByteBuffer.allocateDirect(1 * SIZE * SIZE * 3 * 4).order(ByteOrder.nativeOrder())
    private val outputBuffer: ByteBuffer
    private val rawToCanonical: IntArray
    @Volatile var lastMaxScore: Float = 0f
        private set

    init {
        // Read the model as a stream: openFd() fails when Android packages the
        // .tflite asset compressed inside the APK.
        val modelBytes = context.assets.open("dodgeai.tflite").use { it.readBytes() }
        require(modelBytes.isNotEmpty()) { "Le fichier dodgeai.tflite est vide" }
        val model = ByteBuffer.allocateDirect(modelBytes.size).order(ByteOrder.nativeOrder())
        model.put(modelBytes)
        model.rewind()
        interpreter = Interpreter(model, Interpreter.Options().setNumThreads(2))
        val input = interpreter.getInputTensor(0)
        require(input.dataType().toString() == "FLOAT32") { "Le modèle doit avoir une entrée FLOAT32" }
        inputShape = input.shape()
        require(inputShape.contentEquals(intArrayOf(1, SIZE, SIZE, 3)) || inputShape.contentEquals(intArrayOf(1, 3, SIZE, SIZE))) { "Entrée modèle inattendue: ${inputShape.contentToString()}" }
        val output = interpreter.getOutputTensor(0)
        require(output.dataType().toString() == "FLOAT32") { "La sortie du modèle doit être FLOAT32" }
        outputShape = output.shape()
        val modelLabels = context.assets.open("classes.txt").bufferedReader().useLines { lines ->
            lines.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toList()
        }
        require(modelLabels.size == 6) { "classes.txt doit contenir 6 classes, trouvé: ${modelLabels.size}" }
        val aliases = mapOf(
            "player" to setOf("player", "joueur", "self", "controlled_player"),
            "teammate" to setOf("teammate", "ally", "allie", "allié", "team"),
            "enemy" to setOf("enemy", "opponent", "adversary", "ennemi"),
            "projectile" to setOf("projectile", "bullet", "shot", "tir"),
            "wall" to setOf("wall", "obstacle", "mur"),
            "objective" to setOf("objective", "goal", "objet", "objectif")
        )
        rawToCanonical = IntArray(modelLabels.size) { raw ->
            val name = modelLabels[raw]
            val canonical = aliases.entries.firstOrNull { name in it.value }?.key
                ?: throw IllegalStateException("Classe YOLO inconnue dans classes.txt: $name")
            LABELS.indexOf(canonical)
        }
        require(rawToCanonical.toSet().size == 6) { "classes.txt contient des classes en double ou manquantes: $modelLabels" }
        val elements = outputShape.fold(1) { a, b -> a * b }
        outputBuffer = ByteBuffer.allocateDirect(elements * 4).order(ByteOrder.nativeOrder())
    }

    fun tensorDescription(): String = "input=" + inputShape.contentToString() + ", output=" + outputShape.contentToString()

    fun detect(source: Bitmap): List<Detection> {
        val scale = min(SIZE.toFloat() / source.width, SIZE.toFloat() / source.height)
        val rw = source.width * scale
        val rh = source.height * scale
        val padX = (SIZE - rw) * 0.5f
        val padY = (SIZE - rh) * 0.5f
        val canvasBitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(canvasBitmap)
        // Ultralytics letterbox uses a neutral 114/255 border, not pure black.
        canvas.drawColor(Color.rgb(114, 114, 114))
        canvas.drawBitmap(source, null, android.graphics.RectF(padX, padY, padX + rw, padY + rh),
            Paint(Paint.FILTER_BITMAP_FLAG))
        val pixels = IntArray(SIZE * SIZE)
        canvasBitmap.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        inputBuffer.clear()
        if (inputShape[1] == 3) {
            for (channel in 0..2) for (pixel in pixels) {
                val value = when (channel) { 0 -> Color.red(pixel); 1 -> Color.green(pixel); else -> Color.blue(pixel) }
                inputBuffer.putFloat(value / 255f)
            }
        } else {
            for (pixel in pixels) {
                inputBuffer.putFloat(Color.red(pixel) / 255f)
                inputBuffer.putFloat(Color.green(pixel) / 255f)
                inputBuffer.putFloat(Color.blue(pixel) / 255f)
            }
        }
        inputBuffer.rewind()
        outputBuffer.clear()
        interpreter.run(inputBuffer, outputBuffer)
        outputBuffer.rewind()
        val count = outputBuffer.remaining() / 4
        val values = FloatArray(count) { outputBuffer.float }
        canvasBitmap.recycle()
        val dims = outputShape.drop(1)
        require(dims.size == 2) { "Sortie YOLO inattendue: ${outputShape.contentToString()}" }
        val channelsFirst = dims[0] <= 128 && dims[1] > dims[0]
        val channels = if (channelsFirst) dims[0] else dims[1]
        val candidates = if (channelsFirst) dims[1] else dims[0]
        require(channels >= 10) { "Sortie YOLO sans 4 coordonnées + 6 classes: ${outputShape.contentToString()}" }
        fun at(candidate: Int, channel: Int): Float =
            if (channelsFirst) values[channel * candidates + candidate]
            else values[candidate * channels + channel]
        val found = ArrayList<Detection>()
        var maximumScore = 0f
        for (i in 0 until candidates) {
            val cx = at(i, 0); val cy = at(i, 1)
            val bw = at(i, 2); val bh = at(i, 3)
            var bestId = -1; var bestScore = 0f
            for (id in 0 until 6) {
                val score = at(i, 4 + id)
                if (score > bestScore) { bestScore = score; bestId = rawToCanonical[id] }
                if (score > maximumScore) maximumScore = score
            }
            if (bestScore < 0.05f || bestId < 0) continue
            // Support both normalized and 640-pixel YOLO coordinates.
            val coordinateScale = if (max(max(abs(cx), abs(cy)), max(abs(bw), abs(bh))) <= 2f) SIZE.toFloat() else 1f
            val x = cx * coordinateScale; val y = cy * coordinateScale
            val w = bw * coordinateScale; val h = bh * coordinateScale
            val left = ((x - w * 0.5f - padX) / rw).coerceIn(0f, 1f)
            val top = ((y - h * 0.5f - padY) / rh).coerceIn(0f, 1f)
            val right = ((x + w * 0.5f - padX) / rw).coerceIn(0f, 1f)
            val bottom = ((y + h * 0.5f - padY) / rh).coerceIn(0f, 1f)
            if (right > left && bottom > top) found.add(Detection(bestId, LABELS[bestId], bestScore, left, top, right, bottom))
        }
        lastMaxScore = maximumScore
        return nms(found)
    }

    private fun nms(items: List<Detection>): List<Detection> {
        val result = ArrayList<Detection>()
        for (id in 0 until 6) {
            val sorted = items.filter { it.classId == id }.sortedByDescending { it.confidence }.toMutableList()
            // The training label "player" means the single locally controlled brawler.
            // Keep only its strongest candidate so duplicate low-confidence boxes cannot
            // make the overlay/planner jump between two apparent player positions.
            if (id == PLAYER && sorted.isNotEmpty()) {
                result.add(sorted.first())
                continue
            }
            while (sorted.isNotEmpty() && result.size < 100) {
                val best = sorted.removeAt(0)
                result.add(best)
                sorted.removeAll { iou(best, it) > 0.35f }
            }
        }
        return result
    }
    private fun iou(a: Detection, b: Detection): Float {
        val w = max(0f, min(a.right,b.right)-max(a.left,b.left))
        val h = max(0f, min(a.bottom,b.bottom)-max(a.top,b.top))
        val inter = w*h
        val union = (a.right-a.left)*(a.bottom-a.top)+(b.right-b.left)*(b.bottom-b.top)-inter
        return if (union > 0f) inter/union else 0f
    }
    override fun close() { interpreter.close() }
}
