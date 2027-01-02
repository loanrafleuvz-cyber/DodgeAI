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
    private val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 27f }
    private val detail = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFB8C7E5.toInt(); textSize = 22f }
    private val arrow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF40E0A0.toInt(); strokeWidth = 9f; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val playerDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFD166.toInt() }
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val boxLabel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 23f
        style = Paint.Style.FILL
        isFakeBoldText = true
    }
    @Volatile private var boxes = FloatArray(0)
    @Volatile private var dx = 0f
    @Volatile private var dy = 0f
    @Volatile private var risk = 0f
    @Volatile private var tracks = 0
    @Volatile private var projectileDetections = 0
    @Volatile private var playerDetected = false
    @Volatile private var playerX = 0.5f
    @Volatile private var playerY = 0.5f
    @Volatile private var state = "IA activée • analyse en cours"

    fun update(x: Float, y: Float, danger: Float, count: Int,
               detectedPlayer: Boolean, px: Float, py: Float, projectileCount: Int, detections: FloatArray) {
        dx = x
        dy = y
        risk = danger.coerceIn(0f, 1f)
        tracks = count
        playerDetected = detectedPlayer
        playerX = px.coerceIn(0f, 1f)
        playerY = py.coerceIn(0f, 1f)
        projectileDetections = projectileCount
        boxes = detections
        state = if (risk > 0.05f) "DANGER • esquive conseillée" else "Analyse • pas de danger proche"
        postInvalidate()
    }

    fun setStatus(value: String) {
        state = value
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = 18f
        val top = 36f
        canvas.drawRoundRect(left, top, left + 660f, top + 164f, 22f, 22f, panel)
        canvas.drawText("DODGE AI • $state", left + 16f, top + 38f, title)
        canvas.drawText("Joueur : ${if (playerDetected) "OUI" else "NON"} • Tirs : $projectileDetections • Suivis : $tracks",
            left + 16f, top + 82f, detail)
        canvas.drawText("Risque estimé : ${(risk * 100).toInt()}%", left + 16f, top + 126f, detail)

        // Player anchor is also used to draw threat bearings.
        // Use the actual overlay view size, not the metrics captured when the
        // service started. Android can change the view bounds after rotation,
        // immersive-mode/inset changes, or display-size updates.
        val viewWidth = width.toFloat().coerceAtLeast(1f)
        val viewHeight = height.toFloat().coerceAtLeast(1f)
        val px = playerX * viewWidth
        val py = playerY * viewHeight
        val threatLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 5f
            color = 0xFFFF5252.toInt()
        }
        val projectileLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 7f
            color = 0xFFFFA000.toInt()
        }
        // Each detection is [classId, left, top, right, bottom, confidence].
        val currentBoxes = boxes
        var i = 0
        while (i + 5 < currentBoxes.size) {
            val classId = currentBoxes[i].toInt()
            val l = currentBoxes[i + 1] * screenWidth
            val t = currentBoxes[i + 2] * screenHeight
            val r = currentBoxes[i + 3] * screenWidth
            val b = currentBoxes[i + 4] * screenHeight
            val confidence = currentBoxes[i + 5]
            boxPaint.color = when (classId) {
                0 -> 0xFFFFD166.toInt() // player
                1 -> 0xFF42A5F5.toInt() // teammate
                2 -> 0xFFFF5252.toInt() // enemy
                3 -> 0xFFFF8A00.toInt() // projectile
                4 -> 0xFFB0BEC5.toInt() // wall
                else -> 0xFFAB47BC.toInt() // objective
            }
            boxLabel.color = boxPaint.color
            canvas.drawRect(l, t, r, b, boxPaint)
            val cx = (l + r) * 0.5f
            val cy = (t + b) * 0.5f
            // Bearings to detected enemies/projectiles, not claimed ballistic trajectories.
            if (playerDetected && classId == 2) canvas.drawLine(cx, cy, px, py, threatLine)
            if (playerDetected && classId == 3) canvas.drawLine(cx, cy, px, py, projectileLine)
            val label = when (classId) {
                0 -> "JOUEUR"
                1 -> "ALLIE"
                2 -> "ENNEMI"
                3 -> "TIR"
                4 -> "MUR"
                else -> "OBJECTIF"
            } + " " + (confidence * 100).toInt() + "%"
            canvas.drawText(label, l.coerceAtLeast(4f), (t - 7f).coerceAtLeast(24f), boxLabel)
            i += 6
        }

        if (playerDetected) {
            val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (risk > 0.25f) 0x66FF5252 else 0x6640E0A0
                style = Paint.Style.STROKE
                strokeWidth = 5f
            }
            canvas.drawCircle(px, py, 34f, halo)
            canvas.drawCircle(px, py, 13f, playerDot)
        }
        val decisionTop = (height - 118f).coerceAtLeast(190f)
        canvas.drawRoundRect(18f, decisionTop, 390f, decisionTop + 92f, 16f, 16f, panel)
        canvas.drawText(if (risk > 0.25f) "DECISION : ESQUIVE" else "DECISION : SURVEILLER", 34f, decisionTop + 34f, title)
        canvas.drawText("Menaces : $projectileDetections tirs • Risque " + (risk * 100).toInt() + "%", 34f, decisionTop + 70f, detail)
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
