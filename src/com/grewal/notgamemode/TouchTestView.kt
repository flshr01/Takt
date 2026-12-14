/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for Takt, 2026.
 */

package com.grewal.notgamemode

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View

class TouchTestView(context: Context, labelSize: Float) : View(context) {

    private val samples = ArrayDeque<Long>()
    private val coords = MotionEvent.PointerCoords()
    private var ready = true
    private var singleOnly = false
    private var rate = 0
    private var touchX = -1f
    private var touchY = -1f
    private var tracking = false

    private val expire = object : Runnable {
        override fun run() {
            val last = samples.lastOrNull() ?: return
            val remaining = last / 1_000_000L + REST_MS - SystemClock.uptimeMillis()
            if (remaining > 0) postDelayed(this, remaining) else {
                clearSamples()
                invalidate()
            }
        }
    }

    /** Invalidate both the active stroke and the last result on every mode change. */
    fun setReady(value: Boolean) {
        if (ready == value) return
        ready = value
        reset()
    }

    private val density = resources.displayMetrics.density
    private val ratePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.accent)
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val infoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.note)
        textAlign = Paint.Align.CENTER
        textSize = labelSize
    }
    private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.accent)
        alpha = 100
        strokeWidth = density
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.accent)
        style = Paint.Style.STROKE
        strokeWidth = density
    }
    private val pointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.accent)
    }
    private val stats = context.getString(R.string.test_stats)
    private val hint = context.getString(R.string.test_hint)
    private val moving = context.getString(R.string.test_keep)
    private val single = context.getString(R.string.test_single)
    private val result = context.getString(R.string.test_result)
    private var lastRate = 0
    private var reading = "—"

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!ready) return true
        if (event.pointerCount > 1 || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            reset()
            singleOnly = true
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                reset()
                requestUnbufferedDispatch(event)
                tracking = true
                event.getPointerCoords(0, coords)
                if (!coords.isResampled) consume(event.eventTimeNanos)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!tracking) return true
                for (i in 0 until event.historySize) {
                    event.getHistoricalPointerCoords(0, i, coords)
                    if (!coords.isResampled) consume(event.getHistoricalEventTimeNanos(i))
                }
                event.getPointerCoords(0, coords)
                if (!coords.isResampled) consume(event.eventTimeNanos)
            }
            MotionEvent.ACTION_UP -> {
                tracking = false
                clearSamples(keepResult = true)
                // Announce the stable result once, never hundreds of events per second.
                if (rate > 0) contentDescription =
                    context.getString(R.string.test_stats) + ", " + context.getString(R.string.test_rate, rate)
            }
            MotionEvent.ACTION_CANCEL -> reset()
        }
        touchX = event.x
        touchY = event.y
        invalidate()
        return true
    }

    override fun onDetachedFromWindow() {
        reset()
        super.onDetachedFromWindow()
    }

    private fun reset() {
        tracking = false
        singleOnly = false
        contentDescription = null
        clearSamples()
        invalidate()
    }

    private fun clearSamples(keepResult: Boolean = false) {
        removeCallbacks(expire)
        samples.clear()
        if (!keepResult) rate = 0
    }

    private fun consume(time: Long) {
        val last = samples.lastOrNull()
        if (last != null) {
            if (time <= last) return
            if (time - last >= REST_MS * 1_000_000L) clearSamples()
        }
        while (samples.isNotEmpty() && time - samples.first() > SECOND_NS) {
            samples.removeFirst()
        }
        if (samples.isEmpty()) postDelayed(expire, REST_MS)
        samples.addLast(time)
        val elapsed = time - samples.first()
        // Count intervals, never a display frame, pointer count, or a synthetic point.
        if (elapsed >= MIN_WINDOW_NS) {
            rate = (((samples.size - 1L) * SECOND_NS + elapsed / 2) / elapsed).toInt()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width * .5f
        val caption = infoPaint.textSize
        val compact = height < 94 * density + 4 * caption
        val center = height * (if (compact) .65f else .45f)
        val radius = minOf(width * .39f, height * .30f, 152 * density)
        val showRings = radius >= maxOf(98 * density, 3.8f * caption)
        if (showRings) {
            ringPaint.alpha = 25
            canvas.drawCircle(cx, center, radius, ringPaint)
            ringPaint.alpha = 13
            canvas.drawCircle(cx, center, radius + 12 * density, ringPaint)
        }

        if (tracking && touchX >= 0f) {
            canvas.drawLine(touchX, 0f, touchX, height.toFloat(), crossPaint)
            canvas.drawLine(0f, touchY, width.toFloat(), touchY, crossPaint)
            pointPaint.alpha = 36
            canvas.drawCircle(touchX, touchY, 20 * density, pointPaint)
            ringPaint.alpha = 156
            canvas.drawCircle(touchX, touchY, 13 * density, ringPaint)
            pointPaint.alpha = 255
            canvas.drawCircle(touchX, touchY, 5 * density, pointPaint)
        }

        val room = (width - 36 * density).coerceAtLeast(1f)
        val inner = if (showRings) 1.65f * radius else room
        fun centered(text: String, y: Float, brush: Paint, limit: Float) {
            val original = brush.textSize
            val extent = brush.measureText(text)
            if (extent > limit) brush.textSize *= limit / extent
            canvas.drawText(text, cx, y, brush)
            brush.textSize = original
        }
        if (lastRate != rate) {
            reading = if (rate > 0) context.getString(R.string.test_rate, rate) else "—"
            lastRate = rate
        }
        ratePaint.textSize = minOf(52f * density, height * .6f)
        centered(reading, center, ratePaint, inner)
        if (compact) return
        centered(stats, center + 15 * density + caption, infoPaint, inner)
        if (ready) {
            val label = when {
                singleOnly -> single
                tracking -> moving
                rate > 0 -> result
                else -> hint
            }
            centered(label, height - 24 * density, infoPaint, room)
        }
    }

    companion object {
        private const val SECOND_NS = 1_000_000_000L
        private const val MIN_WINDOW_NS = SECOND_NS / 4
        private const val REST_MS = 350L
    }
}
