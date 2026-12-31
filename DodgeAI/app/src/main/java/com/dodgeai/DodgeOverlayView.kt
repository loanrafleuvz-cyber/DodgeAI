package com.dodgeai
import android.content.Context
import android.graphics.*
import android.view.View
import kotlin.math.*

class DodgeOverlayView(c:Context,private val sw:Int,private val sh:Int):View(c){
 private val bg=Paint(3).apply{color=0xDD101827.toInt()}
 private val title=Paint(3).apply{color=Color.WHITE;textSize=30f}
 private val small=Paint(3).apply{color=0xFFB8C7E5.toInt();textSize=24f}
 private val line=Paint(3).apply{color=0xFF40E0A0.toInt();strokeWidth=9f;style=Paint.Style.STROKE;strokeCap=Paint.Cap.ROUND}
 private val dot=Paint(3).apply{color=0xFFFFD166.toInt()}
 @Volatile private var dx=0f
 @Volatile private var dy=0f
 @Volatile private var risk=0f
 @Volatile private var tracks=0
 @Volatile private var state="Analyse active • attente"
 fun update(x:Float,y:Float,r:Float,n:Int){dx=x;dy=y;risk=r.coerceIn(0f,1f);tracks=n;state=if(risk>.05f)"DANGER ${(risk*100).toInt()}% • direction calculée" else "Aucun danger détecté";postInvalidate()}
 fun setStatus(s:String){state=s;postInvalidate()}
 override fun onDraw(c:Canvas){super.onDraw(c)
  val l=18f;val t=58f;c.drawRoundRect(l,t,l+650f,t+145f,22f,22f,bg)
  c.drawText("DODGE AI • $state",l+18f,t+43f,title)
  c.drawText("Objets suivis : $tracks   Risque : ${(risk*100).toInt()}%",l+18f,t+91f,small)
  val x=sw*.5f;val y=sh*.62f;c.drawCircle(x,y,15f,dot)
  if(abs(dx)+abs(dy)>.05f){val ex=(x+dx*sw*.2f).coerceIn(20f,sw-20f);val ey=(y+dy*sh*.2f).coerceIn(20f,sh-20f);c.drawLine(x,y,ex,ey,line)
   val a=atan2(ey-y,ex-x);val p=Path().apply{moveTo(ex,ey);lineTo(ex-28*cos(a-.5f),ey-28*sin(a-.5f));moveTo(ex,ey);lineTo(ex-28*cos(a+.5f),ey-28*sin(a+.5f))};c.drawPath(p,line)
  }
 }
}