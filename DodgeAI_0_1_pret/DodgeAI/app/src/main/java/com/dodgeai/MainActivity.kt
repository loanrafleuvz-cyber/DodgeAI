package com.dodgeai

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    private val requestCapture = 4102
    private lateinit var status: TextView
    private lateinit var playerXInput: EditText
    private lateinit var playerYInput: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("dodgeai_calibration", Context.MODE_PRIVATE)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP
            setPadding(36, 48, 36, 36)
        }
        status = TextView(this).apply {
            text = "DodgeAI — Autododge expérimental\n\nIndique la position approximative de ton brawler dans la zone de jeu. Les valeurs sont en pourcentage de l'écran."
            textSize = 16f
        }
        playerXInput = EditText(this).apply {
            hint = "Position horizontale (%) — ex. 50"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(prefs.getFloat("player_x", 50f).toString())
        }
        playerYInput = EditText(this).apply {
            hint = "Position verticale (%) — ex. 50"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(prefs.getFloat("player_y", 50f).toString())
        }
        val start = Button(this).apply {
            text = "Démarrer l'analyse d'écran"
            setOnClickListener {
                val x = playerXInput.text.toString().toFloatOrNull()
                val y = playerYInput.text.toString().toFloatOrNull()
                if (x == null || y == null || x !in 0f..100f || y !in 0f..100f) {
                    status.text = "Entre deux valeurs comprises entre 0 et 100."
                    return@setOnClickListener
                }
                prefs.edit().putFloat("player_x", x).putFloat("player_y", y).apply()
                val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                startActivityForResult(manager.createScreenCaptureIntent(), requestCapture)
            }
        }
        val stop = Button(this).apply {
            text = "Arrêter l'analyse"
            setOnClickListener {
                stopService(Intent(this@MainActivity, CaptureService::class.java))
                status.text = "Analyse arrêtée."
            }
        }
        layout.addView(status)
        layout.addView(TextView(this).apply { text = "Position du joueur — X (%)"; textSize = 14f })
        layout.addView(playerXInput)
        layout.addView(TextView(this).apply { text = "Position du joueur — Y (%)"; textSize = 14f })
        layout.addView(playerYInput)
        layout.addView(start)
        layout.addView(stop)
        setContentView(layout)
    }

    @Deprecated("Prototype uses activity result callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == requestCapture && resultCode == Activity.RESULT_OK && data != null) {
            val prefs = getSharedPreferences("dodgeai_calibration", Context.MODE_PRIVATE)
            val service = Intent(this, CaptureService::class.java).apply {
                putExtra("resultCode", resultCode)
                putExtra("projectionData", data)
                putExtra("playerX", prefs.getFloat("player_x", 50f) / 100f)
                putExtra("playerY", prefs.getFloat("player_y", 50f) / 100f)
            }
            startForegroundService(service)
            status.text = "Capture active. Position calibrée manuellement; les recommandations d'esquive sont calculées, sans geste tactile automatique."
        }
    }
}
