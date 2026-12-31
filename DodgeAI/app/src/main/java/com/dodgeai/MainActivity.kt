package com.dodgeai
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.*
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
 private val captureCode=4102
 private val overlayCode=4101
 private lateinit var status:TextView
 private lateinit var x:EditText
 private lateinit var y:EditText
 override fun onCreate(savedInstanceState:Bundle?) {
  super.onCreate(savedInstanceState)
  val prefs=getSharedPreferences("dodgeai_calibration",Context.MODE_PRIVATE)
  val root=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(28,32,28,28); setBackgroundColor(Color.rgb(13,18,31)) }
  fun label(s:String,n:Float,c:Int=Color.WHITE)=TextView(this).apply { text=s; textSize=n; setTextColor(c) }
  root.addView(label("DODGE AI",28f))
  root.addView(label("ASSISTANT D’ESQUIVE • BÊTA",12f,0xFF8FA4CD.toInt()))
  root.addView(label("Analyse de trajectoire",20f).apply { setPadding(0,28,0,8) })
  root.addView(label("Détection expérimentale des objets à l’écran et indication de la direction d’esquive.",14f,Color.LTGRAY))
  status=label("État : prêt. L’autorisation de superposition est nécessaire pour voir les indications dans le jeu.",14f,0xFFFFD166.toInt()).apply { setPadding(0,22,0,16) }
  root.addView(status)
  root.addView(label("POSITION INITIALE DU JOUEUR (%)",12f,0xFF8FA4CD.toInt()))
  x=EditText(this).apply { hint="X : 0 à 100";setSingleLine();setTextColor(Color.WHITE);setText(prefs.getFloat("player_x",50f).toString()) }
  y=EditText(this).apply { hint="Y : 0 à 100";setSingleLine();setTextColor(Color.WHITE);setText(prefs.getFloat("player_y",50f).toString()) }
  root.addView(x);root.addView(y)
  root.addView(Button(this).apply { text="AUTORISER ET DÉMARRER";setOnClickListener {
   val px=x.text.toString().toFloatOrNull();val py=y.text.toString().toFloatOrNull()
   if(px==null||py==null||px !in 0f..100f||py !in 0f..100f){status.text="Valeurs X/Y invalides.";return@setOnClickListener}
   prefs.edit().putFloat("player_x",px).putFloat("player_y",py).apply()
   if(!Settings.canDrawOverlays(this@MainActivity)){status.text="Active l’autorisation « Par-dessus les autres applications » puis reviens ici.";startActivityForResult(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:$packageName")),overlayCode)}
   else requestCapture()
  }})
  root.addView(Button(this).apply { text="ARRÊTER";setOnClickListener { stopService(Intent(this@MainActivity,CaptureService::class.java));status.text="Analyse arrêtée." }})
  root.addView(label("Note : position du joueur manuelle ; détection colorimétrique expérimentale ; aucune commande tactile automatique.",12f,Color.LTGRAY).apply { setPadding(0,20,0,0) })
  setContentView(root)
 }
 private fun requestCapture(){ val m=getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager;startActivityForResult(m.createScreenCaptureIntent(),captureCode) }
 @Deprecated("Legacy result API")
 override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){super.onActivityResult(requestCode,resultCode,data)
  if(requestCode==overlayCode){if(Settings.canDrawOverlays(this))requestCapture() else status.text="Autorisation superposition refusée."}
  if(requestCode==captureCode){if(resultCode==Activity.RESULT_OK&&data!=null){
   val p=getSharedPreferences("dodgeai_calibration",Context.MODE_PRIVATE)
   val i=Intent(this,CaptureService::class.java).apply{putExtra("resultCode",resultCode);putExtra("projectionData",data);putExtra("playerX",p.getFloat("player_x",50f)/100f);putExtra("playerY",p.getFloat("player_y",50f)/100f)}
   startForegroundService(i);status.text="Capture active. Retourne dans Brawl Stars."
  }else status.text="Capture annulée."}
 }
}