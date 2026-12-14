/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for Takt, 2026.
 */

package com.grewal.notgamemode

import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import kotlin.math.roundToInt

fun modeLabel(profile: String) = when (profile) {
    GamePrefs.INHERIT -> R.string.inherit
    "eco" -> R.string.eco
    "normal" -> R.string.normal
    "game" -> R.string.game
    "video" -> R.string.video
    "navigation" -> R.string.navigation
    "camera" -> R.string.camera
    else -> R.string.by_category
}

fun plusLabel(state: PlusStatus) = when (state) {
    PlusStatus.ACTIVE -> R.string.danger_ready
    PlusStatus.WAITING -> R.string.danger_wait
    PlusStatus.FOCUS -> R.string.danger_focus
    PlusStatus.COOLING -> R.string.danger_cooling
    PlusStatus.THERMAL -> R.string.danger_thermal
    PlusStatus.POWER -> R.string.danger_power
    PlusStatus.SAVER -> R.string.danger_saver
    PlusStatus.LOW_BATTERY -> R.string.danger_battery
    PlusStatus.HEALTH -> R.string.danger_health
    PlusStatus.PAUSED -> R.string.danger_pause
    PlusStatus.UNAVAILABLE -> R.string.danger_unavailable
    PlusStatus.RESET_FAILED -> R.string.danger_reset_failed
}

fun zenLabel(mode: String) = when (mode) {
    GamePrefs.INHERIT -> R.string.inherit
    "auto" -> R.string.auto
    "eco" -> R.string.eco
    "balanced" -> R.string.normal
    "performance" -> R.string.performance
    "plus" -> R.string.zen_plus
    else -> R.string.zen_custom
}

/** Shared, font-scalable grouped controls for device and individual app profiles. */
abstract class ProfileActivity : EnglishActivity() {
    protected val prefs by lazy { GamePrefs(this) }
    protected lateinit var body: LinearLayout
    protected lateinit var scroll: ScrollView
    protected fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    protected fun space(width: Int = MATCH_PARENT, height: Int = WRAP_CONTENT) =
        LayoutParams(width, height)
    protected fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    protected fun label(s: CharSequence, size: Int = 16, color: Int = R.color.ink,
                        weight: Int = 400) = TextView(this).apply {
        text = s
        textSize = size.toFloat()
        setTextColor(getColor(color))
        typeface = Typeface.create(Typeface.DEFAULT, weight, false)
        includeFontPadding = false
        setLineSpacing(dp(1).toFloat(), 1f)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        body = column().apply { setPadding(dp(16), 0, dp(16), dp(32)) }
        scroll = ScrollView(this).apply {
            background = Glass.backdrop(context)
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(body, MATCH_PARENT, WRAP_CONTENT)
            setOnApplyWindowInsetsListener { v, insets ->
                val inset = insets.getInsets(WindowInsets.Type.systemBars() or
                    WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                val gap = ((v.resources.displayMetrics.widthPixels - dp(650)) / 2).coerceAtLeast(0)
                v.setPadding(inset.left + gap, inset.top, inset.right + gap, inset.bottom)
                insets
            }
        }
        setContentView(scroll)
    }

    protected fun selectedLabel(pkg: String): String {
        val mode = prefs.mode(pkg)
        val title = getString(zenLabel(mode))
        if (mode != "plus") return title
        return title + " · " + getString(if (prefs.plusConfirmed(pkg)) R.string.danger else R.string.game)
    }

    protected fun LinearLayout.modePicker(pkg: String, name: String) {
        val selected = prefs.mode(pkg)
        row(getText(R.string.mode), getText(zenLabel(selected)), getDrawable(R.drawable.gp_zen)) {
            val modes = GamePrefs.modes(pkg)
            val labels = modes.map {
                when {
                    it == selected -> selectedLabel(pkg)
                    it == "plus" -> getString(R.string.zen_plus) + " · " + getString(R.string.danger)
                    else -> getString(zenLabel(it))
                }
            }
            select(R.string.mode, labels, modes.indexOf(selected)) { index ->
                if (prefs.mode(pkg) != selected || modes[index] == selected) return@select
                val next = modes[index]
                if (next == "plus") {
                    if (!prefs.plusConfirmed(pkg)) confirmPlus(pkg, name)
                } else prefs.choose(pkg, next)
            }
        }
    }

    protected fun confirmPlus(pkg: String, name: String) {
        val version = viewVersion
        val scope = if (pkg == GamePrefs.DEVICE) getString(R.string.danger_phone)
            else getString(R.string.danger_app, name)
        val dialog = AlertDialog.Builder(this)
            .setIcon(R.drawable.gp_danger)
            .setTitle(R.string.danger_title)
            .setMessage(scope + "\n\n" + getString(R.string.danger_warning))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.danger_start) { _, _ ->
                if (version == viewVersion && !isFinishing && !isDestroyed) {
                    prefs.confirmPlus(pkg)
                }
            }.create().let(Glass::show)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
            setTextColor(getColor(R.color.danger))
            filterTouchesWhenObscured = true
        }
    }

    protected fun kernelModeLabels() = listOf(
        R.string.system_default, R.string.eco, R.string.normal, R.string.performance,
    ).map { getString(it) }

    protected fun freq(hz: Int): String {
        if (hz == 0) return getString(R.string.system_default)
        val format = java.text.NumberFormat.getNumberInstance(java.util.Locale.ENGLISH)
        format.isGroupingUsed = false
        format.maximumFractionDigits = 6
        return getString(R.string.gpu_freq, format.format(hz / 1_000_000.0))
    }

    protected fun gpuResult(result: GpuResult) = when (result) {
        GpuResult.UNAVAILABLE -> R.string.gpu_unavailable
        GpuResult.REJECTED -> R.string.gpu_rejected
        GpuResult.CONFIRMED -> R.string.gpu_confirmed
        GpuResult.CONFLICT -> R.string.gpu_conflict
        GpuResult.PENDING -> R.string.gpu_pending
        GpuResult.PAUSED -> R.string.gpu_paused
        GpuResult.SYSTEM -> R.string.gpu_none
    }

    protected fun header(name: CharSequence, icon: Drawable? = null) {
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(ImageButton(this).apply {
            setImageResource(R.drawable.gp_back)
            contentDescription = getText(R.string.back)
            background = Glass.button(context)
            Glass.lift(this, 3)
            setOnClickListener { finish() }
        }, space(dp(48), dp(48)).apply { marginEnd = dp(14) })
        if (icon != null) top.addView(image(icon), space(dp(38), dp(38)).apply {
            marginEnd = dp(12)
        })
        top.addView(label(name, if (icon != null) 23 else if (name == getText(R.string.app_name)) 32 else 28, weight = 700).apply {
            isAccessibilityHeading = true
            letterSpacing = -.03f
            setPadding(0, dp(4), 0, dp(4))
        }, LayoutParams(0, WRAP_CONTENT, 1f))
        body.addView(top, space().apply { topMargin = dp(12) })
    }

    private fun image(icon: Drawable) = ImageView(this).apply {
        setImageDrawable(icon)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    protected fun section(id: Int) {
        body.addView(label(getText(id), 17, R.color.ink, 600).apply {
            isAccessibilityHeading = true
        }, space().apply { topMargin = dp(23); marginStart = dp(12); bottomMargin = dp(9) })
    }

    protected fun hint(s: CharSequence) {
        body.addView(label(s, 13, R.color.note), space().apply {
            topMargin = dp(7)
            marginStart = dp(14)
            marginEnd = dp(14)
        })
    }

    protected fun card(gap: Int = 0): LinearLayout {
        val group = column().apply {
            background = Glass.panel(context, 24)
            Glass.lift(this, 5)
        }
        body.addView(group, space().apply { topMargin = dp(gap) })
        return group
    }

    protected fun phoneCard(value: String, open: () -> Unit) {
        val summary = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(96)
            isBaselineAligned = false
            isScreenReaderFocusable = true
            isFocusable = true
            setPaddingRelative(dp(18), dp(14), dp(14), dp(14))
            background = Glass.profile(context)
            foreground = ripple()
            Glass.lift(this, 7)
            setOnClickListener { open() }
        }
        summary.addView(image(getDrawable(R.drawable.gp_zen)!!), space(dp(48), dp(48)).apply {
            marginEnd = dp(14)
        })
        summary.addView(column().apply {
            addView(label(getText(R.string.phone_profile), 14, R.color.note, 500))
            addView(label(value, if (value.length > 17) 21 else 25, weight = 650).apply {
                letterSpacing = -.02f
            }, space().apply { topMargin = dp(2) })
        }, LayoutParams(0, WRAP_CONTENT, 1f))
        summary.addView(image(getDrawable(R.drawable.gp_arrow)!!), space(dp(20), dp(20)))
        body.addView(summary, space().apply { topMargin = dp(20) })
    }

    protected fun ripple() = RippleDrawable(
        ColorStateList.valueOf(getColor(R.color.ink) and 0x00ffffff or 0x19000000),
        null, android.graphics.drawable.ColorDrawable(-1)
    )

    protected fun LinearLayout.divider() {
        if (childCount == 0) return
        addView(View(context).apply { setBackgroundColor(getColor(R.color.separator)) },
            space(MATCH_PARENT, (resources.displayMetrics.density * .5f).roundToInt().coerceAtLeast(1)).apply { marginStart = dp(16); marginEnd = dp(16) })
    }

    protected fun LinearLayout.row(
        title: CharSequence, value: CharSequence? = null,
        icon: Drawable? = null, caption: CharSequence? = null,
        color: Int = R.color.ink, chevron: Boolean = true, click: (() -> Unit)? = null,
    ) {
        divider()
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
            minimumHeight = dp(if (caption != null) 66 else if (icon != null) 62 else 52)
            setPaddingRelative(dp(16), dp(10), dp(14), dp(10))
            isScreenReaderFocusable = true
            if (click != null) {
                background = ripple()
                isFocusable = true
                setOnClickListener { click() }
            }
        }
        if (icon != null) {
            val size = dp(if (caption != null) 40 else 32)
            row.addView(image(icon), space(size, size).apply { marginEnd = dp(12) })
        }
        val heading = label(title, 16, color, if (icon != null) 500 else 400)
        val content = if (caption == null) heading else column().apply {
            addView(heading)
            addView(label(caption, 13, R.color.note), space().apply { topMargin = dp(3) })
        }
        val text = if (value == null) content else {
            val detail = label(value, 15, if (click != null) R.color.accent else R.color.note)
            val gap = dp(8)
            val needed = android.text.Layout.getDesiredWidth(title, heading.paint) +
                android.text.Layout.getDesiredWidth(value, detail.paint) + gap
            object : LinearLayout(context) {
                init {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(content, space(WRAP_CONTENT))
                    addView(detail, space())
                    detail.gravity = Gravity.END
                }

                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    // The outer row has already reserved space for its icon and chevron.
                    val stack = caption != null || needed > View.MeasureSpec.getSize(widthMeasureSpec)
                    if (stack != (orientation == VERTICAL)) {
                        orientation = if (stack) VERTICAL else HORIZONTAL
                        detail.gravity = if (stack) Gravity.START else Gravity.END
                        detail.setPaddingRelative(0, if (stack) dp(3) else 0, 0, 0)
                    }
                    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                }
            }
        }
        row.addView(text, LayoutParams(0, WRAP_CONTENT, 1f))
        if (chevron && click != null) row.addView(image(getDrawable(R.drawable.gp_arrow)!!),
            space(dp(19), dp(19)).apply { marginStart = dp(4) })
        addView(row, space())
    }

    protected fun LinearLayout.toggle(id: Int, checked: Boolean, icon: Int? = null,
                                      changed: (Boolean) -> Unit) {
        divider()
        addView(Switch(context).apply {
            text = getText(id)
            setTextColor(getColor(R.color.ink))
            textSize = 16f
            minimumHeight = dp(62)
            typeface = Typeface.create(Typeface.DEFAULT, 500, false)
            switchPadding = dp(12)
            switchMinWidth = dp(50)
            showText = false
            splitTrack = false
            setPadding(dp(16), dp(10), dp(16), dp(10))
            if (icon != null) {
                setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
                compoundDrawablePadding = dp(12)
            }
            background = ripple()
            thumbTintList = null
            trackTintList = null
            setThumbResource(R.drawable.gp_thumb)
            setTrackResource(R.drawable.gp_track)
            isChecked = checked
            isSaveEnabled = false
            setOnCheckedChangeListener { _, on -> changed(on) }
        }, space())
    }

    protected fun LinearLayout.slider(id: Int, level: Int, maximum: Int, changed: (Int) -> Unit) {
        divider()
        val caption = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(13), dp(16), 0)
        }
        val number = label(level.toString(), 16, R.color.accent, 500)
        caption.addView(label(getText(id)), LayoutParams(0, WRAP_CONTENT, 1f))
        caption.addView(number)
        addView(caption, space())
        addView(SeekBar(context).apply {
            progressTintList = ColorStateList.valueOf(getColor(R.color.accent))
            progressBackgroundTintList = ColorStateList.valueOf(getColor(R.color.rail))
            thumbTintList = ColorStateList.valueOf(getColor(R.color.accent))
            max = maximum
            progress = level
            keyProgressIncrement = 1
            contentDescription = getText(id)
            isSaveEnabled = false
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                private var dragging = false
                override fun onStartTrackingTouch(bar: SeekBar) { dragging = true }
                override fun onProgressChanged(bar: SeekBar, v: Int, user: Boolean) {
                    number.text = v.toString()
                    if (user && !dragging) changed(v)
                }
                override fun onStopTrackingTouch(bar: SeekBar) {
                    dragging = false
                    changed(bar.progress)
                }
            })
        }, space(MATCH_PARENT, dp(48)).apply { marginStart = dp(3); marginEnd = dp(3) })
    }

    private var viewVersion = 0

    protected fun select(title: Int, labels: List<String>, current: Int, choice: (Int) -> Unit) {
        val version = viewVersion
        AlertDialog.Builder(this).setTitle(title)
            .setSingleChoiceItems(labels.toTypedArray(), current) { dialog, which ->
                dialog.dismiss()
                if (version == viewVersion && !isFinishing && !isDestroyed) choice(which)
            }.setNegativeButton(R.string.cancel, null).create().let(Glass::show)
    }

    protected fun confirm(message: String, positive: Int, action: () -> Unit) {
        val version = viewVersion
        AlertDialog.Builder(this).setMessage(message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(positive) { _, _ ->
                if (version == viewVersion && !isFinishing && !isDestroyed) action()
            }.create().let(Glass::show)
    }

    protected fun rebuild(build: () -> Unit) {
        viewVersion++
        val offset = scroll.scrollY
        body.removeAllViews()
        build()
        scroll.post { scroll.scrollTo(0, offset) }
    }
}
