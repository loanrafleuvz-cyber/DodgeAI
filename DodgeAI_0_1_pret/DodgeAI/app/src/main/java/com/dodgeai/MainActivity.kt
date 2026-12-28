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
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    private val requestCapture = 4102
    private lateinit var status: TextView
    private lateinit var metrics: TextView
    private var receiverRegistered = false

    private val analysisReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != CaptureService.ACTION_ANALYSIS) return
            val count = intent.getFloatArrayExtra(CaptureService.EXTRA_PLAYERS)?.size?.div(6) ?: 0
            metrics.text = "Zones en mouvement suivies : $count\nAnalyse visuelle image par image"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(36, 48, 36, 36) }
        status = TextView(this).apply {
            text = "DodgeAI — analyse de mouvement\n\nAutorise la capture d'écran puis lance Brawl Stars. DodgeAI repère les zones qui bougent et suit leur déplacement. Les boîtes sont des estimations visuelles, pas les hitbox internes du jeu."
            textSize = 17f
        }
        metrics = TextView(this).apply { text = "Aucune analyse en cours."; textSize = 16f; setPadding(0, 28, 0, 28) }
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
        layout.addView(status); layout.addView(metrics); layout.addView(start); layout.addView(stop)
        setContentView(layout)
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
            status.text = "Capture active. Analyse des zones en mouvement, sans reconnaissance des couleurs ni des pseudos."
        } else if (requestCode == requestCapture) status.text = "Autorisation de capture refusée."
    }
}
