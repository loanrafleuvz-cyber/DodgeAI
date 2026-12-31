package com.dodgeai

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    private val captureCode = 4102
    private val overlayCode = 4101
    private lateinit var status: TextView
    private lateinit var x: EditText
    private lateinit var y: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("dodgeai_calibration", Context.MODE_PRIVATE)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP
            setPadding(30, 42, 30, 30)
            setBackgroundColor(Color.rgb(13, 18, 31))
        }
        fun label(value: String, size: Float, color: Int = Color.WHITE) =
            TextView(this).apply { text = value; textSize = size; setTextColor(color) }

        root.addView(label("DODGE AI", 30f))
        root.addView(label("ASSISTANT D’ESQUIVE • BÊTA", 12f, 0xFF8FA4CD.toInt()))
        status = label(if (prefs.getBoolean("tracking_enabled", false)) "SUIVI : ACTIVÉ" else "SUIVI : DÉSACTIVÉ", 16f, 0xFFFFD166.toInt()).apply {
            setPadding(0, 24, 0, 20)
        }
        root.addView(status)
        root.addView(label("Position initiale du joueur (%)", 14f, 0xFFB8C7E5.toInt()))
        x = EditText(this).apply {
            hint = "X : 0 à 100"; setSingleLine(); setTextColor(Color.WHITE)
            setText(prefs.getFloat("player_x", 50f).toString())
        }
        y = EditText(this).apply {
            hint = "Y : 0 à 100"; setSingleLine(); setTextColor(Color.WHITE)
            setText(prefs.getFloat("player_y", 50f).toString())
        }
        root.addView(x)
        root.addView(y)
        root.addView(Button(this).apply {
            text = "ACTIVER LE SUIVI"
            setOnClickListener {
                val px = x.text.toString().toFloatOrNull()
                val py = y.text.toString().toFloatOrNull()
                if (px == null || py == null || px !in 0f..100f || py !in 0f..100f) {
                    status.text = "Entre deux valeurs comprises entre 0 et 100."
                    return@setOnClickListener
                }
                prefs.edit().putFloat("player_x", px).putFloat("player_y", py).apply()
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    status.text = "Autorise l’affichage par-dessus les applications, puis reviens ici."
                    startActivityForResult(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")),
                        overlayCode
                    )
                } else requestCapture()
            }
        })
        root.addView(Button(this).apply {
            text = "DÉSACTIVER LE SUIVI"
            setOnClickListener {
                stopService(Intent(this@MainActivity, CaptureService::class.java))
                prefs.edit().putBoolean("tracking_enabled", false).apply()
                status.text = "SUIVI : DÉSACTIVÉ — analyse arrêtée."
            }
        })
        root.addView(label(
            "L’affichage en jeu indique les objets suivis, le risque et la direction conseillée. " +
                "Les gestes tactiles automatiques ne sont pas encore activés.",
            12f, Color.LTGRAY
        ).apply { setPadding(0, 22, 0, 0) })
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        if (::status.isInitialized) {
            val enabled = getSharedPreferences("dodgeai_calibration", Context.MODE_PRIVATE)
                .getBoolean("tracking_enabled", false)
            status.text = if (enabled) "SUIVI : ACTIVÉ" else "SUIVI : DÉSACTIVÉ"
        }
    }

    private fun requestCapture() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), captureCode)
    }

    @Deprecated("Legacy result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == overlayCode) {
            if (Settings.canDrawOverlays(this)) requestCapture()
            else status.text = "Autorisation de superposition refusée."
        }
        if (requestCode == captureCode) {
            if (resultCode == Activity.RESULT_OK && data != null) {
                val prefs = getSharedPreferences("dodgeai_calibration", Context.MODE_PRIVATE)
                val service = Intent(this, CaptureService::class.java).apply {
                    putExtra("resultCode", resultCode)
                    putExtra("projectionData", data)
                    putExtra("playerX", prefs.getFloat("player_x", 50f) / 100f)
                    putExtra("playerY", prefs.getFloat("player_y", 50f) / 100f)
                }
                startForegroundService(service)
                status.text = "SUIVI : ACTIVÉ — capture et analyse en cours."
            } else status.text = "Capture annulée."
        }
    }
}
