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
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    private val captureCode = 4102
    private val overlayCode = 4101
    private lateinit var status: TextView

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
        status = label(
            if (prefs.getBoolean("tracking_enabled", false)) "SUIVI : ACTIVÉ" else "SUIVI : DÉSACTIVÉ",
            16f, 0xFFFFD166.toInt()
        ).apply { setPadding(0, 24, 0, 20) }
        root.addView(status)
        root.addView(label(
            "Détection automatique du joueur par le modèle YOLO. Aucune coordonnée à saisir.",
            14f, 0xFFB8C7E5.toInt()
        ).apply { setPadding(0, 0, 0, 24) })
        val enableButton = Button(this)
        enableButton.setText("ACTIVER LE SUIVI")
        enableButton.setOnClickListener {
            if (!Settings.canDrawOverlays(this@MainActivity)) {
                status.text = "Autorise l’affichage par-dessus les applications, puis reviens ici."
                startActivityForResult(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")),
                    overlayCode
                )
            } else requestCapture()
        }
        root.addView(enableButton)

        val disableButton = Button(this)
        disableButton.setText("DÉSACTIVER LE SUIVI")
        disableButton.setOnClickListener {
            stopService(Intent(this@MainActivity, CaptureService::class.java))
            prefs.edit().putBoolean("tracking_enabled", false).apply()
            status.text = "SUIVI : DÉSACTIVÉ — analyse arrêtée."
        }
        root.addView(disableButton)
        root.addView(label(
            "Le joueur est repéré automatiquement dans chaque capture. Si la détection manque une image, sa dernière position détectée est conservée. L’overlay affiche les objets suivis, le risque et la direction conseillée.",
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
                val service = Intent(this, CaptureService::class.java).apply {
                    putExtra("resultCode", resultCode)
                    putExtra("projectionData", data)
                    // Initial value only; the YOLO player detection replaces it on the first frame.
                    putExtra("playerX", 0.5f)
                    putExtra("playerY", 0.5f)
                }
                startForegroundService(service)
                status.text = "SUIVI : ACTIVÉ — recherche automatique du joueur."
            } else status.text = "Capture annulée."
        }
    }
}
