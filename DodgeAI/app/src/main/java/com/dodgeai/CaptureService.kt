package com.dodgeai
import android.app.*
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.*
import java.util.concurrent.atomic.AtomicBoolean

class CaptureService:Service(){
 private var projection:MediaProjection?=null
 private var display:VirtualDisplay?=null
 private var reader:ImageReader?=null
 private var overlay:DodgeOverlayView?=null
 private var wm:WindowManager?=null
 private val running=AtomicBoolean(false)
 private val ui=Handler(Looper.getMainLooper())
 private var lastNs=0L
 private var px=.5f
 private var py=.5f
 override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
  notifyForeground()
  if(!Settings.canDrawOverlays(this)){stopSelf();return START_NOT_STICKY}
  val data=intent?.getParcelableExtra<Intent>("projectionData")?:run{stopSelf();return START_NOT_STICKY}
  val code=intent.getIntExtra("resultCode",0);px=intent.getFloatExtra("playerX",.5f);py=intent.getFloatExtra("playerY",.5f)
  try{
   projection=(getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).getMediaProjection(code,data)
   val dm=DisplayMetrics()
   @Suppress("DEPRECATION")
   (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(dm)
   wm=getSystemService(WINDOW_SERVICE) as WindowManager
   overlay=DodgeOverlayView(this,dm.widthPixels,dm.heightPixels)
   val type=if(Build.VERSION.SDK_INT>=26)WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
   val lp=WindowManager.LayoutParams(dm.widthPixels,dm.heightPixels,type,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,PixelFormat.TRANSLUCENT)
   wm?.addView(overlay,lp)
   reader=ImageReader.newInstance(dm.widthPixels,dm.heightPixels,PixelFormat.RGBA_8888,2)
   reader?.setOnImageAvailableListener({r->val im=r.acquireLatestImage()?:return@setOnImageAvailableListener;try{analyze(im)}catch(_:Exception){}finally{im.close()}},null)
   display=projection?.createVirtualDisplay("DodgeAI-screen",dm.widthPixels,dm.heightPixels,dm.densityDpi,DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,reader?.surface,null,null)
   running.set(true)
  }catch(e:Exception){overlay?.setStatus("Erreur : ${e.javaClass.simpleName}");stopSelf()}
  return START_NOT_STICKY
 }
 private fun analyze(im:Image){
  if(!running.get())return
  val plane=im.planes[0];val b=plane.buffer;val bytes=ByteArray(b.remaining());b.get(bytes)
  val now=System.nanoTime();val dt=if(lastNs==0L)1f/30f else ((now-lastNs)/1e9).toFloat().coerceIn(.005f,.1f);lastNs=now
  val v=NativeEngine.processRgba(bytes,im.width,im.height,plane.rowStride,px,py,0f,0f,dt)
  if(v.size>=4)ui.post{overlay?.update(v[0],v[1],v[2],v[3].toInt())}
 }
 private fun notifyForeground(){
  val id="dodgeai_capture"
  if(Build.VERSION.SDK_INT>=26)getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(id,"DodgeAI capture",NotificationManager.IMPORTANCE_LOW))
  val n=if(Build.VERSION.SDK_INT>=26)Notification.Builder(this,id)else Notification.Builder(this)
  startForeground(7,n.setContentTitle("DodgeAI").setContentText("Analyse d’écran active").setSmallIcon(android.R.drawable.ic_menu_compass).build())
 }
 override fun onDestroy(){running.set(false);display?.release();reader?.close();projection?.stop();try{overlay?.let{wm?.removeView(it)}}catch(_:Exception){};overlay=null;NativeEngine.reset();super.onDestroy()}
 override fun onBind(intent:Intent?):IBinder?=null
}