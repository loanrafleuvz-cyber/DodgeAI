package com.dodgeai

import android.content.Context
import android.graphics.Bitmap
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.min

/**
 * Runtime for the DodgeAI YOLO export.
 * Expected model: float32 TFLite, 640x640 RGB, raw YOLO output
 * [1, 4 + classCount, candidates] or [1, candidates, 4 + classCount].
 * Missing model is a supported state: caller keeps neutral motion tracks.
 */
class VisionDetector(context: Context) : AutoCloseable {
    data class Detection(val x: Float, val y: Float, val w: Float, val h: Float,
                         val classId: Int, val confidence: Float)

    companion object {
        const val INPUT_SIZE = 640
        const val CLASS_COUNT = 5
        private const val MODEL_FILE = "dodgeai_yolo.tflite"
        private const val CONFIDENCE_THRESHOLD = 0.38f
        private const val IOU_THRESHOLD = 0.45f
    }

    private val interpreter: Interpreter? = try {
        val fd = context.assets.openFd(MODEL_FILE)
        val input = FileInputStream(fd.fileDescriptor)
        val mapped = input.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
        Interpreter(mapped, Interpreter.Options().setNumThreads(2).apply { setUseXNNPACK(true) })
    } catch (_: Exception) {
        null
    }

    val isReady: Boolean get() = interpreter != null

    fun detect(source: Bitmap): List<Detection> {
        val engine = interpreter ?: return emptyList()
        val scaled = Bitmap.createScaledBitmap(source, INPUT_SIZE, INPUT_SIZE, true)
        val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
        scaled.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
        val input = ByteBuffer.allocateDirect(INPUT_SIZE * INPUT_SIZE * 3 * 4)
            .order(ByteOrder.nativeOrder())
        for (pixel in pixels) {
            input.putFloat(((pixel shr 16) and 255) / 255f)
            input.putFloat(((pixel shr 8) and 255) / 255f)
            input.putFloat((pixel and 255) / 255f)
        }
        input.rewind()

        val tensor = engine.getOutputTensor(0)
        val shape = tensor.shape()
        val dims = shape.lastOrNull() ?: return emptyList()
        val candidates = shape.getOrNull(shape.size - 2) ?: return emptyList()
        val channelsFirst = candidates == 4 + CLASS_COUNT
        val channelCount = if (channelsFirst) candidates else dims
        val candidateCount = if (channelsFirst) dims else candidates
        if (channelCount < 4 + CLASS_COUNT || candidateCount <= 0) return emptyList()
        val output = if (channelsFirst) {
            Array(1) { Array(channelCount) { FloatArray(candidateCount) } }
        } else {
            Array(1) { Array(candidateCount) { FloatArray(channelCount) } }
        }
        engine.run(input, output)

        val raw = ArrayList<Detection>()
        for (i in 0 until candidateCount) {
            fun value(channel: Int): Float =
                if (channelsFirst) output[0][channel][i] else output[0][i][channel]
            var bestClass = -1
            var bestScore = 0f
            for (c in 0 until CLASS_COUNT) {
                val score = value(4 + c)
                if (score > bestScore) { bestScore = score; bestClass = c }
            }
            if (bestScore < CONFIDENCE_THRESHOLD) continue
            val cx = value(0) / INPUT_SIZE
            val cy = value(1) / INPUT_SIZE
            val bw = value(2) / INPUT_SIZE
            val bh = value(3) / INPUT_SIZE
            if (bw <= 0f || bh <= 0f) continue
            raw.add(Detection(
                (cx).coerceIn(0f, 1f), cy.coerceIn(0f, 1f),
                bw.coerceIn(0f, 1f), bh.coerceIn(0f, 1f), bestClass, bestScore
            ))
        }
        if (scaled !== source) scaled.recycle()
        return nonMaximumSuppression(raw)
    }

    private fun nonMaximumSuppression(items: List<Detection>): List<Detection> {
        val kept = ArrayList<Detection>()
        for (candidate in items.sortedByDescending { it.confidence }) {
            if (kept.none { it.classId == candidate.classId && iou(it, candidate) > IOU_THRESHOLD }) {
                kept.add(candidate)
            }
            if (kept.size >= 70) break
        }
        return kept
    }

    private fun iou(a: Detection, b: Detection): Float {
        val left = max(a.x - a.w / 2f, b.x - b.w / 2f)
        val top = max(a.y - a.h / 2f, b.y - b.h / 2f)
        val right = min(a.x + a.w / 2f, b.x + b.w / 2f)
        val bottom = min(a.y + a.h / 2f, b.y + b.h / 2f)
        val intersection = max(0f, right - left) * max(0f, bottom - top)
        val union = a.w * a.h + b.w * b.h - intersection
        return if (union > 0f) intersection / union else 0f
    }

    override fun close() { interpreter?.close() }
}
