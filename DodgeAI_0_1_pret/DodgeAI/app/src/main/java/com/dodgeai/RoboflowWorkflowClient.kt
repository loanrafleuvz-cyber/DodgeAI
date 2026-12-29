package com.dodgeai

import android.graphics.Bitmap
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Roboflow cloud workflow adapter. Calls are deliberately throttled by CaptureService.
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
            connectTimeout = 5000
            readTimeout = 9000
            doOutput = true
            setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("Content-Type", "application/json")
        }
        try {
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream.bufferedReader().use { it.readText() }
            if (code !in 200..299) throw IllegalStateException("Roboflow HTTP $code: ${response.take(240)}")
            return parse(response)
        } finally {
            connection.disconnect()
        }
    }

    private fun parse(json: String): FloatArray {
        val root = JSONObject(json)
        val output = ArrayList<Float>()
        collect(root, output)
        return output.toFloatArray()
    }

    private fun collect(value: Any?, out: MutableList<Float>) {
        when (value) {
            is JSONObject -> {
                val predictions = value.optJSONArray("predictions")
                if (predictions != null) {
                    for (i in 0 until predictions.length()) {
                        val p = predictions.optJSONObject(i) ?: continue
                        val label = p.optString("class", p.optString("label", "")).lowercase()
                        val id = when {
                            label in setOf("player", "self", "me", "player_position") -> 0
                            label in setOf("enemy", "opponent", "enemy_position") -> 1
                            label in setOf("ally", "teammate", "team_mate", "friendly") -> 2
                            label in setOf("enemy_projectile", "projectile_enemy", "enemy_bullet") -> 3
                            label in setOf("ally_projectile", "friendly_projectile", "ally_bullet") -> 4
                            else -> -1
                        }
                        if (id < 0) continue
                        val x = p.optDouble("x", Double.NaN).toFloat()
                        val y = p.optDouble("y", Double.NaN).toFloat()
                        val w = p.optDouble("width", Double.NaN).toFloat()
                        val h = p.optDouble("height", Double.NaN).toFloat()
                        val confidence = p.optDouble("confidence", 0.0).toFloat()
                        if (!x.isFinite() || !y.isFinite() || !w.isFinite() || !h.isFinite()) continue
                        // Workflow detections normally return pixel coordinates; normalize later
                        // in CaptureService using the captured frame dimensions.
                        out.add(x); out.add(y); out.add(w); out.add(h); out.add(id.toFloat()); out.add(confidence)
                    }
                }
                val keys = value.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (key != "predictions") collect(value.opt(key), out)
                }
            }
            is JSONArray -> for (i in 0 until value.length()) collect(value.opt(i), out)
        }
    }
}
