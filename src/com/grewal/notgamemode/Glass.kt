/*
 * SPDX-License-Identifier: Apache-2.0
 * Takt, 2026.
 */
package com.grewal.notgamemode

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.view.WindowManager
import kotlin.math.roundToInt

/** Static, pre-softened light behind translucent controls. Geometry and shaders
 * are cached per size. Neither the list nor the touch meter needs a blur pass. */
object Glass {
    fun backdrop(context: Context): Drawable = Aurora(context)
    fun panel(context: Context, radiusDp: Int = 26): Drawable = Lens(context, radiusDp)
    fun profile(context: Context): Drawable = Lens(context, 28, waves = true)
    fun pill(context: Context, selected: Boolean = false): Drawable =
        Lens(context, 1000, selected = selected)
    fun button(context: Context): Drawable = RippleDrawable(
        ColorStateList.valueOf(context.getColor(R.color.accent) and 0xffffff or 0x23000000),
        pill(context), null
    )

    fun lift(view: View, heightDp: Int) {
        view.clipToOutline = true
        view.elevation = heightDp * view.resources.displayMetrics.density
        val shadow = view.context.getColor(R.color.panel_shadow)
        view.outlineAmbientShadowColor = shadow
        view.outlineSpotShadowColor = shadow
    }

    /** Blur is limited to a separate dialog window and has an opaque fallback. */
    fun show(dialog: AlertDialog): AlertDialog {
        val ctx = dialog.context
        val blur = ctx.getSystemService(WindowManager::class.java)?.isCrossWindowBlurEnabled == true
        dialog.window?.apply {
            setBackgroundDrawable(Lens(ctx, 30, dialog = true))
            setDimAmount(if (blur) 0.32f else 0.48f)
            if (blur) setBackgroundBlurRadius((22 * ctx.resources.displayMetrics.density).roundToInt())
        }
        dialog.show()
        listOf(AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL,
            AlertDialog.BUTTON_POSITIVE).forEach { id ->
            dialog.getButton(id)?.apply {
                isAllCaps = false
                backgroundTintList = null
                minHeight = (48 * resources.displayMetrics.density).roundToInt()
                setTextColor(ctx.getColor(R.color.accent))
                background = button(ctx)
                setPadding((resources.displayMetrics.density * 17).roundToInt(), 0,
                    (resources.displayMetrics.density * 17).roundToInt(), 0)
            }
        }
        return dialog
    }

    private abstract class Surface(val ctx: Context) : Drawable() {
        val density = ctx.resources.displayMetrics.density
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        fun color(id: Int) = ctx.getColor(id)
        override fun setAlpha(alpha: Int) {
            if (paint.alpha != alpha) { paint.alpha = alpha; invalidateSelf() }
        }
        override fun getAlpha() = paint.alpha
        override fun setColorFilter(filter: ColorFilter?) {
            paint.colorFilter = filter
            invalidateSelf()
        }
        @Deprecated("Required by Drawable")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    private class Aurora(ctx: Context) : Surface(ctx) {
        private val sky = ArrayList<Shader>(4)
        private val crest = Path()
        private val current = Path()
        private var light: Shader? = null
        private var reflected: Shader? = null

        override fun onBoundsChange(b: Rect) {
            if (b.isEmpty) return
            val w = b.width().toFloat()
            val h = b.height().toFloat()
            val scale = minOf(w, h * 0.83f)
            fun glow(x: Float, y: Float, radius: Float, res: Int) {
                val tint = color(res)
                sky.add(RadialGradient(w * x, h * y, scale * radius, tint, tint and 0xffffff,
                    Shader.TileMode.CLAMP))
            }
            sky.clear()
            glow(.82f, .03f, .88f, R.color.aurora_sky)
            glow(1.01f, .17f, .56f, R.color.aurora_water)
            glow(-.08f, .48f, .85f, R.color.aurora_iris)
            glow(1.04f, .87f, 1.02f, R.color.aurora_low)
            crest.reset()
            crest.moveTo(0f, .31f * h)
            crest.cubicTo(.33f * w, .16f * h, .69f * w, .29f * h, w, .056f * h)
            crest.lineTo(w, .46f * h)
            crest.lineTo(0f, .46f * h)
            crest.close()
            current.reset()
            current.moveTo(w, .53f * h)
            current.cubicTo(.64f * w, .59f * h, .92f * w, .87f * h, .12f * w, h)
            current.lineTo(w, h)
            current.close()
            reflected = LinearGradient(.68f * w, .68f * h, .99f * w, .86f * h,
                color(R.color.aurora_crest), color(R.color.aurora_fade) and 0xffffff,
                Shader.TileMode.CLAMP)
            light = LinearGradient(.54f * w, .146f * h, .72f * w, .34f * h,
                intArrayOf(color(R.color.aurora_crest), color(R.color.aurora_fade),
                    color(R.color.aurora_fade) and 0xffffff), null, Shader.TileMode.CLAMP)
        }

        override fun draw(canvas: Canvas) {
            if (bounds.isEmpty) return
            val checkpoint = canvas.save()
            canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
            canvas.drawColor(color(R.color.page))
            for (i in sky.indices) {
                paint.shader = sky[i]
                canvas.drawRect(0f, 0f, bounds.width().toFloat(), bounds.height().toFloat(), paint)
            }
            paint.shader = light
            canvas.drawPath(crest, paint)
            paint.shader = reflected
            canvas.drawPath(current, paint)
            canvas.restoreToCount(checkpoint)
        }
    }

    private class Lens(
        ctx: Context, radiusDp: Int, val selected: Boolean = false,
        val waves: Boolean = false, val dialog: Boolean = false
    ) : Surface(ctx) {
        private val maxRadius = radiusDp * density
        private val inner = RectF()
        private val stroke = (density * 1.15f).coerceAtLeast(1f)
        private var radius = 0f
        private var fill: Shader? = null
        private var rim: Shader? = null
        private var silk: Shader? = null
        private val lines = if (waves) Path() else null
        override fun getOutline(outline: Outline) {
            outline.setRoundRect(bounds, radius)
            outline.alpha = .74f
        }

        override fun onBoundsChange(b: Rect) {
            if (b.isEmpty) return
            val x = b.left.toFloat()
            val y = b.top.toFloat()
            val w = b.width().toFloat()
            val h = b.height().toFloat()
            radius = minOf(maxRadius, w * .5f, h * .5f)
            inner.set(b)
            inner.inset(stroke * .5f, stroke * .5f)
            val top = color(if (selected) R.color.pill_top else R.color.panel_top)
            val bottom = color(if (selected) R.color.pill_bottom else R.color.panel_bottom)
            fill = LinearGradient(x, y, x + w * .36f, y + h,
                if (dialog) color(R.color.card) and 0xFFFFFF or 0xEF000000.toInt() else top,
                if (dialog) color(R.color.card) else bottom, Shader.TileMode.CLAMP)
            // Opposite highlights follow the long diagonal, even on wide single rows.
            val edge = color(R.color.panel_edge)
            rim = LinearGradient(x, y, x + w, y + h,
                intArrayOf(color(R.color.panel_glint), edge, edge, color(R.color.panel_reflect)),
                floatArrayOf(0f, .32f, .67f, 1f), Shader.TileMode.CLAMP)
            if (lines != null) {
                val start = x + w * .60f
                val finish = x + w * .94f
                val shade = color(R.color.wave)
                silk = LinearGradient(start, y, finish, y, intArrayOf(shade and 0xffffff,
                    shade, color(R.color.wave_end), shade and 0xffffff),
                    floatArrayOf(0f, .56f, .85f, 1f), Shader.TileMode.CLAMP)
                lines.reset()
                for (i in 0..7) {
                    val step = i * .035f
                    lines.moveTo(start, y + h * (.46f + step))
                    lines.cubicTo(x + w * .73f, y + h * (.94f - step),
                        x + w * .79f, y + h * (.01f + step), finish, y + h * (.35f + step))
                }
            }
        }

        override fun draw(canvas: Canvas) {
            if (bounds.isEmpty) return
            paint.style = Paint.Style.FILL
            paint.shader = fill
            canvas.drawRoundRect(inner, radius, radius, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = stroke
            paint.shader = rim
            canvas.drawRoundRect(inner, radius, radius, paint)
            if (lines != null) {
                paint.shader = silk
                canvas.drawPath(lines, paint)
            }
        }
    }
}
