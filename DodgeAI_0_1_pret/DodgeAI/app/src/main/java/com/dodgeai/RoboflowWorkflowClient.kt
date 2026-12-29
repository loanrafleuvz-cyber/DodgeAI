package com.dodgeai

import android.graphics.Bitmap
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Roboflow cloud workflow adapter. Accepts the common Workflows response shapes:
 * predictions arrays, nested outputs, and alternate bounding-box field names.
 * The API key is supplied at runtime and is never compiled into the APK.
 */
object RoboflowWorkflowClient {
    private const val ENDPOINT = "https://serverless.roboflow.com/infer/workflows/loans-workspace-dviha/brawl-stars-detection-en-combat-1798533206069"

    fun detect(bitmap: Bitmap, apiKey: String): FloatArray {
        require(apiKey.isNotBlank()) { "Clé API Roboflow absente" }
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
            connectTimeout = 7000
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
            if (code !in 200..299) throw IllegalStateException("Roboflow HTTP $code: ${response.take(220)}")
            return parse(response)
        } finally {
            connection.disconnect()
        }
    }

    private fun parse(json: String): FloatArray {
        val root = JSONObject(json)
        val output = ArrayList<Float>()
        collect(root, output)
        if (output.isEmpty()) {
            throw IllegalStateException(
                "Réponse reçue, mais aucune boîte exploitable. Structure: ${describe(root)}. " +
                    "Le workflow doit exposer les prédictions (pas seulement output_image)."
            )
        }
        return output.toFloatArray()
    }

    private fun describe(value: JSONObject): String {
        val keys = value.keys().asSequence().take(12).toList()
        return keys.joinToString(", ").ifBlank { "objet JSON vide" }.take(100)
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
            .mapNotNull { key -> p.opt(key) as? String }
            .firstOrNull { it.isNotBlank() }
            .orEmpty()
        val label = normalizeLabel(rawLabel)
        return when {
            label in setOf("player", "self", "me", "player_position", "joueur") -> 0
            label in setOf("enemy", "opponent", "enemy_position", "ennemi") -> 1
            label in setOf("ally", "teammate", "team_mate", "friendly", "allie") -> 2
            label in setOf("enemy_projectile", "projectile_enemy", "enemy_bullet", "projectile_ennemi") -> 3
            label in setOf("ally_projectile", "friendly_projectile", "ally_bullet", "projectile_allie") -> 4
            label.startsWith("brawler") || label.startsWith("brawleur") -> 5
            label == "projectile" || label == "projectiles" || label == "tir" || label == "missile" -> 6
            else -> -1
        }
    }

    private fun appendDetection(p: JSONObject, out: MutableList<Float>) {
        val id = labelId(p)
        if (id < 0) return

        // Some workflow blocks put the rectangle in a nested object.
        val box = p.optJSONObject("bounding_box")
            ?: p.optJSONObject("bbox")
            ?: p.optJSONObject("box")
            ?: p

        var x = number(box, "x", "center_x", "cx")
        var y = number(box, "y", "center_y", "cy")
        var w = number(box, "width", "w")
        var h = number(box, "height", "h")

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

        val confidence = number(p, "confidence", "score", "probability").let {
            if (it.isFinite()) it else 0f
        }
        out.add(x); out.add(y); out.add(w); out.add(h); out.add(id.toFloat()); out.add(confidence)
    }

    private fun collect(value: Any?, out: MutableList<Float>) {
        when (value) {
            is JSONObject -> {
                // Inspect every object, not just objects directly inside a "predictions" key.
                // Workflows may wrap detections in outputs/results/steps or custom block names.
                appendDetection(value, out)
                val keys = value.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val child = value.opt(key)
                    if (child is JSONObject || child is JSONArray) collect(child, out)
                }
            }
            is JSONArray -> for (i in 0 until value.length()) collect(value.opt(i), out)
        }
    }
}
