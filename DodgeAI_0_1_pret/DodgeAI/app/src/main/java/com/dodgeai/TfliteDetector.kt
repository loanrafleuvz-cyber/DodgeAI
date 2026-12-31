package com.dodgeai

import android.content.Context
import android.graphics.Bitmap
import org.tensorflow.lite.support.image.TensorImage
import org.tensorflow.lite.task.vision.detector.ObjectDetector
import java.io.Closeable

/**
 * On-device detector adapter.
 *
 * The trained model must be installed at:
 * app/src/main/assets/dodgeai.tflite
 *
 * It must be an object-detection model compatible with the TFLite Task
 * Vision ObjectDetector API and include the required model metadata.
 */
class TfliteDetector(context: Context) : Closeable {
    data class Detection(
        val label: String,
        val confidence: Float,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    ) {
        val centerX: Float get() = (left + right) * 0.5f
        val centerY: Float get() = (top + bottom) * 0.5f
        val width: Float get() = right - left
        val height: Float get() = bottom - top
    }

    private val detector: ObjectDetector

    init {
        val options = ObjectDetector.ObjectDetectorOptions.builder()
            .setMaxResults(40)
            .setScoreThreshold(0.35f)
            .build()
        detector = ObjectDetector.createFromFileAndOptions(
            context.applicationContext,
            "dodgeai.tflite",
            options
        )
    }

    fun detect(bitmap: Bitmap): List<Detection> {
        val image = TensorImage.fromBitmap(bitmap)
        return detector.detect(image).mapNotNull { result ->
            val category = result.categories.maxByOrNull { it.score } ?: return@mapNotNull null
            val box = result.boundingBox
            Detection(
                label = category.label,
                confidence = category.score,
                left = (box.left / bitmap.width).coerceIn(0f, 1f),
                top = (box.top / bitmap.height).coerceIn(0f, 1f),
                right = (box.right / bitmap.width).coerceIn(0f, 1f),
                bottom = (box.bottom / bitmap.height).coerceIn(0f, 1f)
            )
        }
    }

    override fun close() {
        detector.close()
    }
}
