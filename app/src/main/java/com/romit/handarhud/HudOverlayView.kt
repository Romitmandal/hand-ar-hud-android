package com.romit.handarhud

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.hypot
import kotlin.math.max

/**
 * High-FPS sci-fi AR HUD overlay.
 * All Paints, RectFs, and coordinate buffers are pre-allocated to keep onDraw() allocation-free.
 */
class HudOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density

    // Cached tracking state.
    private var hasHand = false
    private val rawLandmarksX = FloatArray(LANDMARK_COUNT)
    private val rawLandmarksY = FloatArray(LANDMARK_COUNT)
    private val screenX = FloatArray(LANDMARK_COUNT)
    private val screenY = FloatArray(LANDMARK_COUNT)

    private var inputImageWidth = 480
    private var inputImageHeight = 640
    private var isFrontCamera = true
    private var landmarksAreMirrored = true

    private var detectedGestureText = "SCANNING"
    private var lastCommandText = "NONE"
    private var telemetryText = "FPS: 0  |  INF: 0 ms"
    private var isLocked = false
    private var isReadyPalm = false
    private var isActionsEnabled = true
    private var pinchDistance = 1f
    private var bottomInsetPx = 0f

    private var actionPulseStartMs = 0L
    private var actionPulseLabel = ""

    // Reusable drawing geometry (zero allocations in onDraw).
    private val reticleOuterRect = RectF()
    private val reticleInnerRect = RectF()
    private val hudCardRect = RectF()
    private val statusChipRect = RectF()

    // Paints.
    private val glowLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 9f * density
        color = Color.argb(65, 0, 229, 255)
    }

    private val coreLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 2.6f * density
        color = COLOR_CYAN
    }

    private val jointHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(90, 0, 229, 255)
    }

    private val jointCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }

    private val tipRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        color = COLOR_CYAN
    }

    private val reticleOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.6f * density
        color = COLOR_CYAN
    }

    private val reticleInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 1.5f * density
        color = Color.argb(180, 0, 229, 255)
    }

    private val pulseRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.2f * density
        color = COLOR_GREEN
    }

    private val pinchLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
        color = COLOR_GREEN
    }

    private val scanBracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.SQUARE
        strokeWidth = 2f * density
        color = Color.argb(95, 0, 229, 255)
    }

    private val hudCardFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(205, 6, 14, 24)
    }

    private val hudCardBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * density
        color = Color.argb(120, 0, 229, 255)
    }

    private val statusChipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(210, 0, 229, 255)
    }

    private val gestureTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_TEXT_PRIMARY
        textSize = 15.5f * density
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }

    private val commandTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_CYAN
        textSize = 12f * density
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }

    private val telemetryTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_TEXT_SECONDARY
        textSize = 11f * density
        typeface = Typeface.MONOSPACE
        textAlign = Paint.Align.RIGHT
    }

    private val centerHintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(165, 0, 229, 255)
        textSize = 11.5f * density
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    private val pulseLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_GREEN
        textSize = 14f * density
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    fun setBottomInsetPx(insetPx: Int) {
        bottomInsetPx = insetPx.toFloat()
        postInvalidateOnAnimation()
    }

    fun updateTrackingState(
        result: HandTrackingResult,
        evaluation: GestureEvaluation,
        isFrontCamera: Boolean,
        isActionsEnabled: Boolean,
        lastCommand: String,
        fps: Int
    ) {
        this.isFrontCamera = isFrontCamera
        this.landmarksAreMirrored = result.isMirrored
        this.inputImageWidth = if (result.inputImageWidth > 0) result.inputImageWidth else 480
        this.inputImageHeight = if (result.inputImageHeight > 0) result.inputImageHeight else 640
        this.isLocked = evaluation.isLocked
        this.isActionsEnabled = isActionsEnabled
        this.isReadyPalm = evaluation.gesture == GestureType.OPEN_PALM && !evaluation.isLocked
        this.pinchDistance = evaluation.pinchDistance

        if (result.landmarks.size == LANDMARK_COUNT) {
            hasHand = true
            for (i in 0 until LANDMARK_COUNT) {
                val pt = result.landmarks[i]
                rawLandmarksX[i] = pt.x
                rawLandmarksY[i] = pt.y
            }
        } else {
            hasHand = false
        }

        detectedGestureText = when {
            !hasHand -> "NO HAND"
            isLocked -> "${evaluation.gesture.displayLabel} • LOCKED"
            evaluation.gesture == GestureType.OPEN_PALM -> "OPEN PALM • READY"
            else -> evaluation.gesture.displayLabel
        }

        lastCommandText = "LAST: $lastCommand"
        telemetryText = "FPS: $fps  |  INF: ${result.inferenceTimeMs} ms"

        postInvalidateOnAnimation()
    }

    fun triggerActionPulse(label: String) {
        actionPulseStartMs = SystemClock.uptimeMillis()
        actionPulseLabel = label
        postInvalidateOnAnimation()
    }

    fun clearHand() {
        hasHand = false
        detectedGestureText = "NO HAND"
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val viewW = width.toFloat()
        val viewH = height.toFloat()
        if (viewW <= 0f || viewH <= 0f) return

        val nowMs = SystemClock.uptimeMillis()
        val accentColor = resolveAccentColor()

        applyAccentColor(accentColor)

        if (hasHand) {
            mapLandmarksToScreen(viewW, viewH)
            drawHandSkeleton(canvas)
            drawPinchIndicator(canvas)
            drawPalmReticle(canvas, nowMs)
        } else {
            drawCenterScannerBrackets(canvas, viewW, viewH)
        }

        val animatingPulse = drawActionPulse(canvas, nowMs, viewW, viewH)
        drawHudReadoutCard(canvas, viewW, viewH, accentColor)

        if (hasHand || animatingPulse) {
            postInvalidateOnAnimation()
        }
    }

    private fun resolveAccentColor(): Int {
        return when {
            isLocked -> COLOR_AMBER
            !isActionsEnabled -> COLOR_SLATE
            isReadyPalm -> COLOR_CYAN_BRIGHT
            hasHand -> COLOR_CYAN
            else -> COLOR_CYAN
        }
    }

    private fun applyAccentColor(color: Int) {
        val r = Color.red(color)
        val g = Color.green(color)
        val b = Color.blue(color)

        glowLinePaint.color = Color.argb(if (isReadyPalm) 95 else 60, r, g, b)
        coreLinePaint.color = color
        jointHaloPaint.color = Color.argb(if (isReadyPalm) 125 else 85, r, g, b)
        tipRingPaint.color = color
        reticleOuterPaint.color = color
        reticleInnerPaint.color = Color.argb(175, r, g, b)
        hudCardBorderPaint.color = Color.argb(if (isReadyPalm) 185 else 115, r, g, b)
        statusChipPaint.color = color
        commandTextPaint.color = color
    }

    /**
     * Maps normalized hand landmarks to view coordinates matching CameraX PreviewView FILL_CENTER.
     * Mirrors X naturally for front camera when input landmarks are not already mirrored.
     */
    private fun mapLandmarksToScreen(viewW: Float, viewH: Float) {
        val imgW = inputImageWidth.toFloat()
        val imgH = inputImageHeight.toFloat()
        val scale = max(viewW / imgW, viewH / imgH)
        val scaledW = imgW * scale
        val scaledH = imgH * scale
        val offsetX = (viewW - scaledW) * 0.5f
        val offsetY = (viewH - scaledH) * 0.5f
        val shouldMirrorX = isFrontCamera && !landmarksAreMirrored

        for (i in 0 until LANDMARK_COUNT) {
            val normX = if (shouldMirrorX) 1f - rawLandmarksX[i] else rawLandmarksX[i]
            screenX[i] = normX * scaledW + offsetX
            screenY[i] = rawLandmarksY[i] * scaledH + offsetY
        }
    }

    private fun drawHandSkeleton(canvas: Canvas) {
        // Outer glow pass.
        for (i in HAND_CONNECTIONS.indices step 2) {
            val start = HAND_CONNECTIONS[i]
            val end = HAND_CONNECTIONS[i + 1]
            canvas.drawLine(
                screenX[start], screenY[start],
                screenX[end], screenY[end],
                glowLinePaint
            )
        }

        // Crisp inner core pass.
        for (i in HAND_CONNECTIONS.indices step 2) {
            val start = HAND_CONNECTIONS[i]
            val end = HAND_CONNECTIONS[i + 1]
            canvas.drawLine(
                screenX[start], screenY[start],
                screenX[end], screenY[end],
                coreLinePaint
            )
        }

        // Joint nodes.
        val baseHaloRadius = 7.5f * density
        val tipHaloRadius = 11f * density
        val coreRadius = 3.1f * density
        val tipRingRadius = 8.2f * density

        for (i in 0 until LANDMARK_COUNT) {
            val cx = screenX[i]
            val cy = screenY[i]
            val isTip = isFingertip(i)
            canvas.drawCircle(cx, cy, if (isTip) tipHaloRadius else baseHaloRadius, jointHaloPaint)
            canvas.drawCircle(cx, cy, coreRadius, jointCorePaint)
            if (isTip) {
                canvas.drawCircle(cx, cy, tipRingRadius, tipRingPaint)
            }
        }
    }

    private fun drawPinchIndicator(canvas: Canvas) {
        if (pinchDistance >= PINCH_PREVIEW_THRESHOLD) return

        val tx = screenX[THUMB_TIP]
        val ty = screenY[THUMB_TIP]
        val ix = screenX[INDEX_TIP]
        val iy = screenY[INDEX_TIP]
        val midX = (tx + ix) * 0.5f
        val midY = (ty + iy) * 0.5f

        val isTriggered = pinchDistance < GestureDetector.DEFAULT_PINCH_THRESHOLD
        pinchLinePaint.color = if (isTriggered) COLOR_GREEN else COLOR_CYAN
        canvas.drawLine(tx, ty, ix, iy, pinchLinePaint)

        val ringRadius = if (isTriggered) 14f * density else 10f * density
        canvas.drawCircle(midX, midY, ringRadius, pinchLinePaint)
    }

    private fun drawPalmReticle(canvas: Canvas, nowMs: Long) {
        val palmX = screenX[MIDDLE_MCP]
        val palmY = screenY[MIDDLE_MCP]
        val wristX = screenX[WRIST]
        val wristY = screenY[WRIST]

        val handSpanPx = hypot(palmX - wristX, palmY - wristY)
        val minR = 26f * density
        val maxR = 72f * density
        val outerRadius = (handSpanPx * 0.56f).coerceIn(minR, maxR)
        val innerRadius = outerRadius * 0.70f

        reticleOuterRect.set(
            palmX - outerRadius, palmY - outerRadius,
            palmX + outerRadius, palmY + outerRadius
        )
        reticleInnerRect.set(
            palmX - innerRadius, palmY - innerRadius,
            palmX + innerRadius, palmY + innerRadius
        )

        val outerAngle = (nowMs % 3600L) * 0.1f
        val innerAngle = -((nowMs % 2400L) * 0.15f)

        // Three rotating outer arc segments.
        for (k in 0 until 3) {
            canvas.drawArc(reticleOuterRect, outerAngle + k * 120f, 68f, false, reticleOuterPaint)
        }

        // Four counter-rotating inner tick arcs.
        for (k in 0 until 4) {
            canvas.drawArc(reticleInnerRect, innerAngle + k * 90f, 36f, false, reticleInnerPaint)
        }

        // Subtle crosshair at palm center.
        val crossLen = 5.5f * density
        canvas.drawLine(palmX - crossLen, palmY, palmX + crossLen, palmY, reticleInnerPaint)
        canvas.drawLine(palmX, palmY - crossLen, palmX, palmY + crossLen, reticleInnerPaint)
    }

    private fun drawCenterScannerBrackets(canvas: Canvas, viewW: Float, viewH: Float) {
        val boxHalf = minOf(viewW, viewH) * 0.25f
        val cx = viewW * 0.5f
        val cy = viewH * 0.48f
        val cornerLen = 22f * density

        val l = cx - boxHalf
        val r = cx + boxHalf
        val t = cy - boxHalf
        val b = cy + boxHalf

        // Top-left
        canvas.drawLine(l, t, l + cornerLen, t, scanBracketPaint)
        canvas.drawLine(l, t, l, t + cornerLen, scanBracketPaint)
        // Top-right
        canvas.drawLine(r, t, r - cornerLen, t, scanBracketPaint)
        canvas.drawLine(r, t, r, t + cornerLen, scanBracketPaint)
        // Bottom-left
        canvas.drawLine(l, b, l + cornerLen, b, scanBracketPaint)
        canvas.drawLine(l, b, l, b - cornerLen, scanBracketPaint)
        // Bottom-right
        canvas.drawLine(r, b, r - cornerLen, b, scanBracketPaint)
        canvas.drawLine(r, b, r, b - cornerLen, scanBracketPaint)

        canvas.drawText("SHOW HAND TO ENGAGE HUD", cx, b + 24f * density, centerHintPaint)
    }

    private fun drawActionPulse(
        canvas: Canvas,
        nowMs: Long,
        viewW: Float,
        viewH: Float
    ): Boolean {
        val elapsed = nowMs - actionPulseStartMs
        if (actionPulseStartMs == 0L || elapsed >= PULSE_DURATION_MS) return false

        val progress = elapsed.toFloat() / PULSE_DURATION_MS.toFloat()
        val alpha = ((1f - progress) * 235f).toInt().coerceIn(0, 255)
        val cx = if (hasHand) screenX[MIDDLE_MCP] else viewW * 0.5f
        val cy = if (hasHand) screenY[MIDDLE_MCP] else viewH * 0.48f
        val radius = (32f + progress * 90f) * density

        pulseRingPaint.alpha = alpha
        canvas.drawCircle(cx, cy, radius, pulseRingPaint)

        if (actionPulseLabel.isNotEmpty()) {
            pulseLabelPaint.alpha = alpha
            canvas.drawText(actionPulseLabel, cx, cy - 28f * density - progress * 22f * density, pulseLabelPaint)
        }
        return true
    }

    private fun drawHudReadoutCard(
        canvas: Canvas,
        viewW: Float,
        viewH: Float,
        accentColor: Int
    ) {
        val marginH = 14f * density
        val cardHeight = 68f * density
        val marginBottom = 16f * density + bottomInsetPx

        val left = marginH
        val right = viewW - marginH
        val bottom = viewH - marginBottom
        val top = bottom - cardHeight
        val corner = 14f * density

        hudCardRect.set(left, top, right, bottom)
        canvas.drawRoundRect(hudCardRect, corner, corner, hudCardFillPaint)
        canvas.drawRoundRect(hudCardRect, corner, corner, hudCardBorderPaint)

        // Left vertical accent bar inside card.
        statusChipRect.set(left + 10f * density, top + 14f * density, left + 13.5f * density, bottom - 14f * density)
        statusChipPaint.color = accentColor
        canvas.drawRoundRect(statusChipRect, 2f * density, 2f * density, statusChipPaint)

        val textLeft = left + 24f * density
        val textRight = right - 14f * density

        // Row 1: Detected gesture name.
        canvas.drawText(detectedGestureText, textLeft, top + 28f * density, gestureTextPaint)

        // Row 2: Last command (left) + FPS / inference time (right).
        canvas.drawText(lastCommandText, textLeft, bottom - 16f * density, commandTextPaint)
        canvas.drawText(telemetryText, textRight, bottom - 16f * density, telemetryTextPaint)
    }

    private fun isFingertip(index: Int): Boolean {
        return index == 4 || index == 8 || index == 12 || index == 16 || index == 20
    }

    companion object {
        private const val LANDMARK_COUNT = 21
        private const val WRIST = 0
        private const val THUMB_TIP = 4
        private const val INDEX_TIP = 8
        private const val MIDDLE_MCP = 9
        private const val PINCH_PREVIEW_THRESHOLD = 0.09f
        private const val PULSE_DURATION_MS = 480L

        private val COLOR_CYAN = Color.parseColor("#00E5FF")
        private val COLOR_CYAN_BRIGHT = Color.parseColor("#4DF3FF")
        private val COLOR_GREEN = Color.parseColor("#00FF9C")
        private val COLOR_AMBER = Color.parseColor("#FFB300")
        private val COLOR_SLATE = Color.parseColor("#7899AC")
        private val COLOR_TEXT_PRIMARY = Color.parseColor("#E8F9FF")
        private val COLOR_TEXT_SECONDARY = Color.parseColor("#92B9CA")

        // Standard MediaPipe 21-landmark hand skeleton edges (pairs of indices).
        private val HAND_CONNECTIONS = intArrayOf(
            0, 1, 1, 2, 2, 3, 3, 4,         // Thumb
            0, 5, 5, 6, 6, 7, 7, 8,         // Index
            5, 9, 9, 10, 10, 11, 11, 12,    // Middle
            9, 13, 13, 14, 14, 15, 15, 16,  // Ring
            13, 17, 0, 17, 17, 18, 18, 19, 19, 20 // Palm & Pinky
        )
    }
}
