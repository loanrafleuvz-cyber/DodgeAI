package com.dodgeai

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

class DodgeOverlayView(context: Context, private val screenWidth: Int, private val screenHeight: Int) : View(context) {
    private val panel = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xDD101827.toInt() }
    private val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 29f }
    private val detail = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFB8C7E5.toInt(); textSize = 24f }
    private val arrow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF40E0A0.toInt(); strokeWidth = 9f; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val playerDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFD166.toInt() }
    @Volatile private var dx = 0f
    @Volatile private var dy = 0f
    @Volatile private var risk = 0f
    @Volatile private var tracks = 0
    @Volatile private var state = "IA activée • analyse en cours"

    fun update(x: Float, y: Float, danger: Float, count: Int) {
        dx = x
        dy = y
        risk = danger.coerceIn(0f, 1f)
        tracks = count
        state = if (risk > 0.05f) "DANGER • direction calculée" else "Aucun danger immédiat"
        postInvalidate()
    }

    fun setStatus(value: String) {
        state = value
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = 18f
        val top = 48f
        canvas.drawRoundRect(left, top, left + 660f, top + 150f, 22f, 22f, panel)
        canvas.drawText("DODGE AI • $state", left + 18f, top + 43f, title)
        canvas.drawText("Objets suivis : $tracks   Risque : ${(risk * 100).toInt()}%", left + 18f, top + 94f, detail)

        val px = screenWidth * 0.5f
        val py = screenHeight * 0.62f
        canvas.drawCircle(px, py, 15f, playerDot)
        if (abs(dx) + abs(dy) > 0.05f) {
            val endX = (px + dx * screenWidth * 0.20f).coerceIn(20f, screenWidth - 20f)
            val endY = (py + dy * screenHeight * 0.20f).coerceIn(20f, screenHeight - 20f)
            canvas.drawLine(px, py, endX, endY, arrow)
            val angle = atan2(endY - py, endX - px)
            val head = Path().apply {
                moveTo(endX, endY)
                lineTo(endX - 28f * cos(angle - 0.5f), endY - 28f * sin(angle - 0.5f))
                moveTo(endX, endY)
                lineTo(endX - 28f * cos(angle + 0.5f), endY - 28f * sin(angle + 0.5f))
            }
            canvas.drawPath(head, arrow)
        }
    }
}
