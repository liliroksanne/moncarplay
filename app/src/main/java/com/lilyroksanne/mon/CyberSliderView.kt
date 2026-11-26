package com.lilyroksanne.mon

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

/**
 * Sleek, razor-thin cyberpunk slider that looks identical across all CarPlay Android ROMs
 * (replacing bloated stock OEM SeekBars). Offers a tall invisible touch target while
 * visually drawing a crisp 4dp glowing rail and minimal vertical neon capsule thumb.
 */
internal class CyberSliderView(
    context: Context,
    private val activeColor: Int = Color.rgb(0, 240, 255),
    private val thumbColor: Int = Color.rgb(255, 42, 133),
    private val trackColor: Int = Color.rgb(34, 18, 60)
) : View(context) {

    var max: Int = 100
        set(value) {
            field = value.coerceAtLeast(1)
            if (progress > field) progress = field
            invalidate()
        }

    var progress: Int = 0
        set(value) {
            val clamped = value.coerceIn(0, max)
            if (field != clamped) {
                field = clamped
                invalidate()
            }
        }

    var onChange: ((value: Int, fromUser: Boolean) -> Unit)? = null
    var onStartDrag: (() -> Unit)? = null
    var onEndDrag: ((value: Int) -> Unit)? = null

    private val density = context.resources.displayMetrics.density
    private val trackHeight = 4f * density
    private val thumbW = 6f * density
    private val thumbH = 14f * density
    private val padH = 8f * density
    private val rect = RectF()

    private val paintTrack = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = trackColor
        style = Paint.Style.FILL
    }
    private val paintTrackStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = (activeColor and 0x00FFFFFF) or 0x44000000
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val paintActive = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = activeColor
        style = Paint.Style.FILL
    }
    private val paintGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = (activeColor and 0x00FFFFFF) or 0x38000000
        style = Paint.Style.FILL
    }
    private val paintThumb = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = thumbColor
        style = Paint.Style.FILL
    }
    private val paintThumbCore = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private var isDragging = false

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= padH * 2f || h <= 0f) return

        val cy = h * 0.5f
        val left = padH
        val right = w - padH
        val railW = right - left
        val ratio = (progress.toFloat() / max.toFloat()).coerceIn(0f, 1f)
        val activeX = left + railW * ratio
        val r = trackHeight * 0.5f

        val alphaScale = if (isEnabled) 255 else 110
        paintActive.alpha = alphaScale
        paintThumb.alpha = alphaScale
        paintThumbCore.alpha = alphaScale

        // Base rail
        rect.set(left, cy - r, right, cy + r)
        canvas.drawRoundRect(rect, r, r, paintTrack)
        canvas.drawRoundRect(rect, r, r, paintTrackStroke)

        // Active neon fill + subtle outer glow
        if (activeX > left + 1f) {
            if (isEnabled) {
                rect.set(left, cy - r - density, activeX, cy + r + density)
                canvas.drawRoundRect(rect, r + density, r + density, paintGlow)
            }
            rect.set(left, cy - r, activeX, cy + r)
            canvas.drawRoundRect(rect, r, r, paintActive)
        }

        // Sleek minimal vertical capsule thumb
        val tw = if (isDragging) thumbW * 1.25f else thumbW
        val th = if (isDragging) thumbH * 1.15f else thumbH
        rect.set(activeX - tw * 0.5f, cy - th * 0.5f, activeX + tw * 0.5f, cy + th * 0.5f)
        canvas.drawRoundRect(rect, tw * 0.5f, tw * 0.5f, paintThumb)

        // Thin bright core line inside thumb
        val coreW = 2f * density
        val coreH = th * 0.52f
        rect.set(activeX - coreW * 0.5f, cy - coreH * 0.5f, activeX + coreW * 0.5f, cy + coreH * 0.5f)
        canvas.drawRoundRect(rect, coreW * 0.5f, coreW * 0.5f, paintThumbCore)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                isDragging = true
                onStartDrag?.invoke()
                updateFromTouch(event.x)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDragging) {
                    updateFromTouch(event.x)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isDragging) {
                    isDragging = false
                    updateFromTouch(event.x)
                    onEndDrag?.invoke(progress)
                    parent?.requestDisallowInterceptTouchEvent(false)
                    invalidate()
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateFromTouch(x: Float) {
        val left = padH
        val railW = (width.toFloat() - padH * 2f).coerceAtLeast(1f)
        val ratio = ((x - left) / railW).coerceIn(0f, 1f)
        val next = (ratio * max + 0.5f).toInt().coerceIn(0, max)
        if (next != progress) {
            progress = next
            onChange?.invoke(next, true)
        }
    }
}
