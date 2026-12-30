package com.dodgeai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.min

/**
 * Runtime for a DodgeAI YOLOv8/YOLO11-style TFLite export.
 *
 * Contract:
 * - float32 input [1, 640, 640, 3], RGB in [0,1]
 * - raw output [1, 9, N] or [1, N, 9], xywh in model pixels,
 *   followed by five class scores (no objectness channel).
 * - output boxes are mapped back through the letterbox transform and
 *   returned normalized to the ORIGINAL captured screen dimensions.
 *
 * The model must be trained on the five DodgeAI classes. A generic COCO
 * detector is not compatible with this class mapping.
 */
class VisionDetector(context: Context) : AutoCloseable {
    data class Detection(
        val x: Float, val y: Float, val w: Float, val h: Float,
        val classId: Int, val confidence: Float
    )

    companion object {
        const val INPUT_SIZE = 640
        const val CLASS_COUNT = 5
        private const val MODEL_FILE = "dodgeai_yolo.tflite"
        private const val CONFIDENCE_THRESHOLD = 0.42f
        private const val IOU_THRESHOLD = 0.45f
        private const val LETTERBOX_COLOR = 114
    }

    private val interpreter: Interpreter? = try {
        context.assets.openFd(MODEL_FILE).use { fd ->
            FileInputStream(fd.fileDescriptor).channel.use { channel ->
                val mapped = channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
                Interpreter(mapped, Interpreter.Options().setNumThreads(2).apply {
                    setUseXNNPACK(true)
                }).also { model ->
                    val input = model.getInputTensor(0)
                    val shape = input.shape()
                    require(shape.contentEquals(intArrayOf(1, INPUT_SIZE, INPUT_SIZE, 3))) {
                        "Entrée TFLite incompatible: ${shape.contentToString()}"
                    }
                    require(input.dataType() == DataType.FLOAT32) {
                        "Le modèle doit utiliser une entrée FLOAT32"
                    }
                    require(model.getOutputTensor(0).dataType() == DataType.FLOAT32) {
                        "La sortie du modèle doit être FLOAT32"
                    }
                }
            }
        }
    } catch (_: Exception) {
        null
    }

    val isReady: Boolean get() = interpreter != null

    fun detect(source: Bitmap): List<Detection> {
        val engine = interpreter ?: return emptyList()
        if (source.width <= 0 || source.height <= 0) return emptyList()

        // Letterbox instead of stretching: preserve the game's aspect ratio.
        val scale = min(INPUT_SIZE.toFloat() / source.width, INPUT_SIZE.toFloat() / source.height)
        val resizedW = (source.width * scale).toInt().coerceAtLeast(1)
        val resizedH = (source.height * scale).toInt().coerceAtLeast(1)
        val scaleX = resizedW.toFloat() / source.width
        val scaleY = resizedH.toFloat() / source.height
        val padX = (INPUT_SIZE - resizedW) / 2f
        val padY = (INPUT_SIZE - resizedH) / 2f
        val modelBitmap = Bitmap.createBitmap(INPUT_SIZE, INPUT_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(modelBitmap)
        canvas.drawColor(Color.rgb(LETTERBOX_COLOR, LETTERBOX_COLOR, LETTERBOX_COLOR))
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(
            source,
            null,
            RectF(padX, padY, padX + resizedW, padY + resizedH),
            paint
        )

        val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
        modelBitmap.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
        val input = ByteBuffer.allocateDirect(INPUT_SIZE * INPUT_SIZE * 3 * 4)
            .order(ByteOrder.nativeOrder())
        for (pixel in pixels) {
            input.putFloat(((pixel shr 16) and 255) / 255f)
            input.putFloat(((pixel shr 8) and 255) / 255f)
            input.putFloat((pixel and 255) / 255f)
        }
        input.rewind()
        modelBitmap.recycle()

        val shape = engine.getOutputTensor(0).shape()
        if (shape.size != 3 || shape[0] != 1) return emptyList()
        val channelsFirst = shape[1] == 4 + CLASS_COUNT
        val channelCount = if (channelsFirst) shape[1] else shape[2]
        val candidateCount = if (channelsFirst) shape[2] else shape[1]
        if (channelCount != 4 + CLASS_COUNT || candidateCount <= 0) return emptyList()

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
                if (score.isFinite() && score > bestScore) {
                    bestScore = score
                    bestClass = c
                }
            }
            if (bestClass < 0 || bestScore < CONFIDENCE_THRESHOLD) continue

            val modelCx = value(0)
            val modelCy = value(1)
            val modelW = value(2)
            val modelH = value(3)
            if (!modelCx.isFinite() || !modelCy.isFinite() ||
                !modelW.isFinite() || !modelH.isFinite() ||
                modelW <= 1f || modelH <= 1f) continue

            // Undo letterbox padding and scaling, then normalize to source screen.
            val left = ((modelCx - modelW / 2f - padX) / scaleX).coerceIn(0f, source.width.toFloat())
            val top = ((modelCy - modelH / 2f - padY) / scaleY).coerceIn(0f, source.height.toFloat())
            val right = ((modelCx + modelW / 2f - padX) / scaleX).coerceIn(0f, source.width.toFloat())
            val bottom = ((modelCy + modelH / 2f - padY) / scaleY).coerceIn(0f, source.height.toFloat())
            val boxW = right - left
            val boxH = bottom - top
            if (boxW < 2f || boxH < 2f) continue

            raw.add(
                Detection(
                    x = ((left + right) / 2f) / source.width,
                    y = ((top + bottom) / 2f) / source.height,
                    w = boxW / source.width,
                    h = boxH / source.height,
                    classId = bestClass,
                    confidence = bestScore.coerceIn(0f, 1f)
                )
            )
        }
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

    override fun close() {
        interpreter?.close()
    }
}
