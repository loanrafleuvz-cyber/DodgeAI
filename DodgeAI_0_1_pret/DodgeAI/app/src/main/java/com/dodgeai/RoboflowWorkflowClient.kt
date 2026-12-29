package com.dodgeai

import android.graphics.Bitmap
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

/**
 * Roboflow cloud workflow adapter. Accepts the common Workflows response shapes:
 * predictions arrays, nested outputs, and alternate bounding-box field names.
 * The API key is supplied at runtime and is never compiled into the APK.
 */
object RoboflowWorkflowClient {
    private const val ENDPOINT = "https://serverless.roboflow.com/infer/workflows/loans-workspace-dviha/brawl-stars-detection-en-combat-1798533206069"

    private class RetryableRoboflowException(message: String) : Exception(message)

    fun detect(bitmap: Bitmap, apiKey: String): FloatArray {
        require(apiKey.isNotBlank()) { "Clé API Roboflow absente" }
        var lastError: Exception? = null
        repeat(2) { attempt ->
            try {
                return detectOnce(bitmap, apiKey)
            } catch (e: SocketTimeoutException) {
                // A read timeout must release the in-flight slot immediately.
                // Retrying another long request here can freeze cloud detection
                // for nearly a minute; the next capture cycle will try again.
                throw IllegalStateException(
                    "Roboflow n'a pas répondu à temps. Nouvelle capture au prochain cycle.",
                    e
                )
            } catch (e: RetryableRoboflowException) {
                lastError = e
            }
            if (attempt == 0) Thread.sleep(500)
        }
        throw IllegalStateException(
            "Délai Roboflow dépassé après 2 tentatives. Vérifie la connexion et la disponibilité du workflow.",
            lastError
        )
    }

    private fun detectOnce(bitmap: Bitmap, apiKey: String): FloatArray {
        val jpeg = ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 72, out)
            out.toByteArray()
        }
        val payload = JSONObject().put(
            "inputs",
            JSONObject().put(
                "image",
                JSONObject().put("type", "base64").put("value", Base64.encodeToString(jpeg, Base64.NO_WRAP))
            )
        )
        val connection = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 8000
            readTimeout = 15000
            doOutput = true
            setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
        }
        try {
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code == 408 || code == 429 || code in 500..599) {
                throw RetryableRoboflowException("Roboflow HTTP $code: ${response.take(180)}")
            }
            if (code !in 200..299) throw IllegalStateException("Roboflow HTTP $code: ${response.take(220)}")
            return parse(response)
        } finally {
            connection.disconnect()
        }
    }

    private fun parse(json: String): FloatArray {
        val root = JSONTokener(json).nextValue()
        val output = ArrayList<Float>()
        val seen = HashSet<String>()
        collect(root, output, seen)
        val hasPredictionContainer = containsPredictionOutput(root)
        val hasPredictionItems = hasNonEmptyPredictionOutput(root)
        if (output.isEmpty() && (!hasPredictionContainer || hasPredictionItems)) {
            throw IllegalStateException(
                if (!hasPredictionContainer) {
                    "Réponse reçue sans sortie de prédictions exploitable. Structure: ${describe(root)}. " +
                        "Dans Roboflow, expose le bloc Predictions en sortie, pas seulement output_image."
                } else {
                    "Roboflow a renvoyé des prédictions, mais aucune boîte n'a passé le contrôle du format, des coordonnées et du seuil de confiance. " +
                        "Vérifie les champs x/y/width/height, class et confidence. Structure: ${describe(root)}."
                }
            )
        }
        // A genuinely empty predictions container is a valid no-target frame.
        return suppressOverlaps(output.toFloatArray())
    }

    // Non-maximum suppression removes multiple overlapping boxes for the same
    // object while preserving separate nearby projectiles and different classes.
    private fun suppressOverlaps(values: FloatArray): FloatArray {
        if (values.size < 12) return values
        val count = values.size / 6
        val order = (0 until count).sortedByDescending { values[it * 6 + 5] }
        val kept = ArrayList<Int>()
        for (index in order) {
            val offset = index * 6
            val cx = values[offset]
            val cy = values[offset + 1]
            val w = values[offset + 2]
            val h = values[offset + 3]
            val classId = values[offset + 4]
            val left = cx - w / 2f
            val top = cy - h / 2f
            val right = cx + w / 2f
            val bottom = cy + h / 2f
            var overlaps = false
            for (chosen in kept) {
                val other = chosen * 6
                if (values[other + 4] != classId) continue
                val ol = values[other] - values[other + 2] / 2f
                val ot = values[other + 1] - values[other + 3] / 2f
                val oright = values[other] + values[other + 2] / 2f
                val obottom = values[other + 1] + values[other + 3] / 2f
                val iw = (minOf(right, oright) - maxOf(left, ol)).coerceAtLeast(0f)
                val ih = (minOf(bottom, obottom) - maxOf(top, ot)).coerceAtLeast(0f)
                val intersection = iw * ih
                val union = w * h + values[other + 2] * values[other + 3] - intersection
                val iou = if (union > 0f) intersection / union else 0f
                if (iou > 0.65f) {
                    overlaps = true
                    break
                }
            }
            if (!overlaps) kept.add(index)
        }
        val result = ArrayList<Float>(kept.size * 6)
        for (index in kept) for (j in 0..5) result.add(values[index * 6 + j])
        return result.toFloatArray()
    }

    private fun containsPredictionOutput(value: Any?): Boolean {
        return when (value) {
            is JSONObject -> {
                val keys = value.keys()
                var found = false
                while (keys.hasNext() && !found) {
                    val key = keys.next()
                    val child = value.opt(key)
                    if (key.equals("predictions", true) || key.equals("detections", true) ||
                        key.equals("objects", true)) found = child is JSONArray || child is JSONObject
                    if (!found && (child is JSONObject || child is JSONArray)) {
                        found = containsPredictionOutput(child)
                    }
                }
                found
            }
            is JSONArray -> (0 until value.length()).any { containsPredictionOutput(value.opt(it)) }
            else -> false
        }
    }

    private fun hasNonEmptyPredictionOutput(value: Any?, insidePredictionContainer: Boolean = false): Boolean {
        return when (value) {
            is JSONObject -> {
                val detectionFields = arrayOf(
                    "class", "label", "class_name", "category",
                    "x", "center_x", "cx", "bbox", "bounding_box", "box",
                    "x_min", "xmin", "left", "x1"
                )
                if (insidePredictionContainer && detectionFields.any { value.has(it) }) return true
                val keys = value.keys()
                var found = false
                while (keys.hasNext() && !found) {
                    val key = keys.next()
                    val child = value.opt(key)
                    val isPredictionKey = key.equals("predictions", true) ||
                        key.equals("detections", true) || key.equals("objects", true)
                    if (isPredictionKey && child is JSONArray && child.length() > 0) {
                        found = true
                    } else if (child is JSONObject || child is JSONArray) {
                        found = hasNonEmptyPredictionOutput(child, insidePredictionContainer || isPredictionKey)
                    }
                }
                found
            }
            is JSONArray -> {
                if (insidePredictionContainer && value.length() > 0) true
                else (0 until value.length()).any { hasNonEmptyPredictionOutput(value.opt(it), insidePredictionContainer) }
            }
            else -> false
        }
    }

    private fun describe(value: Any?): String {
        val keys = when (value) {
            is JSONObject -> value.keys().asSequence().take(12).toList()
            is JSONArray -> listOf("tableau[${value.length()}]")
            else -> listOf(value?.javaClass?.simpleName ?: "vide")
        }
        return keys.joinToString(", ").ifBlank { "sortie vide" }.take(100)
    }

    private fun normalizeLabel(value: String): String {
        return value.trim().lowercase()
            .replace("é", "e").replace("è", "e").replace("ê", "e")
            .replace("à", "a").replace("â", "a")
            .replace("ù", "u").replace("û", "u")
            .replace("î", "i").replace("ï", "i")
            .replace("ô", "o").replace("ç", "c")
            .replace(Regex("[^a-z0-9_ ]"), " ")
            .replace(Regex("\\s+"), " ")
    }

    private fun number(obj: JSONObject, vararg names: String): Float {
        for (name in names) {
            val value = obj.opt(name)
            if (value is Number) return value.toFloat()
            if (value is String) value.toFloatOrNull()?.let { return it }
        }
        return Float.NaN
    }

    private fun labelId(p: JSONObject): Int {
        val rawLabel = sequenceOf("class", "label", "class_name", "name", "category")
            .mapNotNull { key ->
                when (val value = p.opt(key)) {
                    is String -> value
                    is JSONObject -> value.optString("name").takeIf { it.isNotBlank() }
                    else -> null
                }
            }
            .firstOrNull { it.isNotBlank() }
            .orEmpty()
        val label = normalizeLabel(rawLabel)
        return when {
            label in setOf("player", "self", "me", "player_position", "joueur") -> 0
            label in setOf("enemy", "opponent", "enemy_position", "ennemi") -> 1
            label in setOf("ally", "teammate", "team_mate", "friendly", "allie") -> 2
            label in setOf("enemy_projectile", "projectile_enemy", "enemy_bullet", "projectile_ennemi") -> 3
            label in setOf("ally_projectile", "friendly_projectile", "ally_bullet", "projectile_allie") -> 4
            label.contains("brawler") || label.contains("brawleur") -> 5
            label.contains("projectile") || label.contains("missile") || label == "tir" -> 6
            // Keep detections from unfamiliar Roboflow class names visible in neutral grey.
            // Team/role must never be guessed from an unknown label.
            // Unknown but explicit labels may be shown neutrally. An object with
            // coordinates but NO label is not a detection and must be rejected.
            label.isNotBlank() -> 7
            else -> -1
        }
    }

    private fun appendDetection(p: JSONObject, out: MutableList<Float>, seen: MutableSet<String>) {
        val id = labelId(p)
        if (id < 0) return

        // Some workflow blocks put the rectangle in a nested object.
        val boxObject = p.optJSONObject("bounding_box")
            ?: p.optJSONObject("bbox")
            ?: p.optJSONObject("box")
        val boxArray = p.optJSONArray("bounding_box")
            ?: p.optJSONArray("bbox")
            ?: p.optJSONArray("box")
        val box = boxObject ?: p

        var x = if (boxArray != null && boxArray.length() >= 4) {
            (boxArray.opt(0) as? Number)?.toFloat() ?: Float.NaN
        } else number(box, "x", "center_x", "cx")
        var y = if (boxArray != null && boxArray.length() >= 4) {
            (boxArray.opt(1) as? Number)?.toFloat() ?: Float.NaN
        } else number(box, "y", "center_y", "cy")
        var w = if (boxArray != null && boxArray.length() >= 4) {
            (boxArray.opt(2) as? Number)?.toFloat() ?: Float.NaN
        } else number(box, "width", "w")
        var h = if (boxArray != null && boxArray.length() >= 4) {
            (boxArray.opt(3) as? Number)?.toFloat() ?: Float.NaN
        } else number(box, "height", "h")

        // Support corner coordinates as well as center-x/center-y rectangles.
        if (!x.isFinite() || !y.isFinite() || !w.isFinite() || !h.isFinite()) {
            val left = number(box, "x_min", "xmin", "left", "x1")
            val top = number(box, "y_min", "ymin", "top", "y1")
            val right = number(box, "x_max", "xmax", "right", "x2")
            val bottom = number(box, "y_max", "ymax", "bottom", "y2")
            if (left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite()) {
                x = (left + right) / 2f
                y = (top + bottom) / 2f
                w = right - left
                h = bottom - top
            }
        }
        if (!x.isFinite() || !y.isFinite() || !w.isFinite() || !h.isFinite() || w <= 0f || h <= 0f) return
        if (w > 10000f || h > 10000f || kotlin.math.abs(x) > 10000f || kotlin.math.abs(y) > 10000f) return

        val rawConfidence = number(p, "confidence", "score", "probability").let {
            if (it.isFinite()) it else number(box, "confidence", "score", "probability")
        }
        // Some custom Workflow blocks omit confidence. Keep a correctly labelled
        // box in that case, but mark its score as unknown instead of inventing one.
        val confidence = if (rawConfidence.isFinite()) rawConfidence.coerceIn(0f, 1f) else -1f
        if (confidence >= 0f && confidence < 0.35f) return
        // Some workflow outputs repeat the same prediction in both "predictions"
        // and "outputs". Keep each rectangle only once.
        val signature = listOf(x, y, w, h, id.toFloat()).joinToString("|") { "%.3f".format(java.util.Locale.US, it) }
        if (!seen.add(signature)) return
        out.add(x); out.add(y); out.add(w); out.add(h); out.add(id.toFloat()); out.add(confidence)
    }

    private fun collect(value: Any?, out: MutableList<Float>, seen: MutableSet<String>) {
        when (value) {
            is JSONObject -> {
                // Inspect every object, not just objects directly inside a "predictions" key.
                // Workflows may wrap detections in outputs/results/steps or custom block names.
                appendDetection(value, out, seen)
                val keys = value.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val child = value.opt(key)
                    if (child is JSONObject || child is JSONArray) collect(child, out, seen)
                }
            }
            is JSONArray -> for (i in 0 until value.length()) collect(value.opt(i), out, seen)
        }
    }
}
