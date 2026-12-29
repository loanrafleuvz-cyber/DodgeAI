package com.dodgeai

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.net.Uri
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    private val requestCapture = 4102
    private lateinit var status: TextView
    private lateinit var metrics: TextView
    private var receiverRegistered = false

    private val analysisReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != CaptureService.ACTION_ANALYSIS) return
            val count = intent.getFloatArrayExtra(CaptureService.EXTRA_DETECTIONS)?.size?.div(6) ?: 0
            metrics.text = "Détections classées : $count\nAnalyse d'écran en cours"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(36, 48, 36, 36) }
        status = TextView(this).apply {
            text = "DodgeAI — détection expérimentale Roboflow\n\nConfigure ta clé Roboflow, autorise la capture d'écran puis lance Brawl Stars. Les boîtes sont des estimations visuelles, pas les hitbox internes du jeu."
            textSize = 17f
        }
        metrics = TextView(this).apply { text = "Aucune analyse en cours."; textSize = 16f; setPadding(0, 28, 0, 28) }
        val configure = Button(this).apply {
            text = "Configurer la clé API Roboflow"
            setOnClickListener { showApiKeyDialog() }
        }
        val start = Button(this).apply {
            text = "Démarrer l'analyse d'écran"
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                    status.text = "Autorise l'affichage par-dessus les autres applications, puis appuie encore sur Démarrer."
                    return@setOnClickListener
                }
                val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                startActivityForResult(manager.createScreenCaptureIntent(), requestCapture)
            }
        }
        val stop = Button(this).apply {
            text = "Arrêter l'analyse"
            setOnClickListener {
                stopService(Intent(this@MainActivity, CaptureService::class.java))
                stopService(Intent(this@MainActivity, FloatingOverlayService::class.java))
                status.text = "Analyse arrêtée."
                metrics.text = "Aucune analyse en cours."
            }
        }
        layout.addView(status); layout.addView(metrics); layout.addView(configure); layout.addView(start); layout.addView(stop)
        setContentView(layout)
    }

    private fun showApiKeyDialog() {
        val field = EditText(this).apply {
            hint = "Clé privée Roboflow"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(getSharedPreferences("dodgeai_private", MODE_PRIVATE).getString("roboflow_key", ""))
        }
        AlertDialog.Builder(this)
            .setTitle("Clé API Roboflow")
            .setMessage("La clé est enregistrée dans les préférences privées de l'application. Ne la partage pas et ne l'ajoute pas à GitHub.")
            .setView(field)
            .setPositiveButton("Enregistrer") { _, _ ->
                getSharedPreferences("dodgeai_private", MODE_PRIVATE).edit().putString("roboflow_key", field.text.toString().trim()).apply()
                status.text = if (field.text.toString().isBlank()) "Clé Roboflow supprimée." else "Clé Roboflow enregistrée sur cet appareil."
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(CaptureService.ACTION_ANALYSIS)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(analysisReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else { @Suppress("DEPRECATION") registerReceiver(analysisReceiver, filter) }
        receiverRegistered = true
    }

    override fun onStop() {
        if (receiverRegistered) { unregisterReceiver(analysisReceiver); receiverRegistered = false }
        super.onStop()
    }

    @Deprecated("Prototype uses activity result callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == requestCapture && resultCode == Activity.RESULT_OK && data != null) {
            val service = Intent(this, CaptureService::class.java).apply {
                putExtra("resultCode", resultCode)
                putExtra("projectionData", data)
            }
            startForegroundService(service)
            startForegroundService(Intent(this, FloatingOverlayService::class.java))
            status.text = "Capture active. Le workflow Roboflow est appelé si une clé API est configurée."
        } else if (requestCode == requestCapture) status.text = "Autorisation de capture refusée."
    }
}
