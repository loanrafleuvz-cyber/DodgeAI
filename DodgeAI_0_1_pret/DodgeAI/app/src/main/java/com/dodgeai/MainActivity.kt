package com.dodgeai

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    private val requestCapture = 4102
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 48, 36, 36)
        }
        status = TextView(this).apply {
            text = "DodgeAI prototype 0.1\n\nCapture vidéo uniquement : aucun geste n'est injecté dans le jeu.\n\nCalibrage du personnage et des couleurs à effectuer."
            textSize = 17f
        }
        val start = Button(this).apply {
            text = "Démarrer l'analyse d'écran"
            setOnClickListener {
                val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                startActivityForResult(manager.createScreenCaptureIntent(), requestCapture)
            }
        }
        val stop = Button(this).apply {
            text = "Arrêter l'analyse"
            setOnClickListener { stopService(Intent(this@MainActivity, CaptureService::class.java)); status.text = "Analyse arrêtée." }
        }
        layout.addView(status); layout.addView(start); layout.addView(stop)
        setContentView(layout)
    }

    @Deprecated("Prototype uses activity result callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == requestCapture && resultCode == Activity.RESULT_OK && data != null) {
            val service = Intent(this, CaptureService::class.java).apply {
                putExtra("resultCode", resultCode); putExtra("projectionData", data)
            }
            startForegroundService(service)
            status.text = "Capture active. Le moteur estime les menaces; aucune commande tactile n'est envoyée."
        }
    }
}
