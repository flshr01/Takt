/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for Takt, 2026.
 */

package com.grewal.notgamemode

import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView

class TouchTestActivity : EnglishActivity() {
    private lateinit var measurement: TouchTestView
    private lateinit var status: TextView
    private lateinit var selection: TouchOptions
    private var request: GameModeService.Companion.Preview? = null
    private var started = 0L
    private var available = false
    private var canChooseRate = false
    private var resumed = false

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTitle(R.string.touch_test_title)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val source = intent.getStringExtra(AppSettingsActivity.EXTRA_PACKAGE)
        val profile = GamePrefs(this).active(source).resolve(emptyList(), false).touch
        available = SysfsTouchBackend.canSetGameMode()
        canChooseRate = available && SysfsTouchBackend.reportMode() in 0..1
        selection = profile.copy(
            enabled = available && (savedInstanceState?.getBoolean("game") ?: profile.enabled),
            fast = canChooseRate && (savedInstanceState?.getBoolean("fast") ?: profile.fast),
        )
        val config = resources.configuration
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Glass.backdrop(context)
            setOnApplyWindowInsetsListener { view, insets ->
                val bar = insets.getInsets(WindowInsets.Type.systemBars() or
                    WindowInsets.Type.displayCutout())
                val side = maxOf(dp(16), (dp(config.screenWidthDp) - bar.left - bar.right - dp(650)) / 2)
                view.setPadding(bar.left + side, bar.top + dp(10), bar.right + side, bar.bottom + dp(12))
                insets
            }
        }
        // In a short window, keep the whole lower area available to the gesture.
        val compact = available && config.screenHeightDp < 460 && config.screenWidthDp >= 460
        val heading = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
        }
        val leading = if (compact) modePicker() else TextView(this).apply {
            text = getText(R.string.touch_test_title)
            textSize = 26f
            typeface = Typeface.create(Typeface.DEFAULT, 700, false)
            setTextColor(getColor(R.color.ink))
            isAccessibilityHeading = true
        }
        heading.addView(leading, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        heading.addView(Button(this).apply {
            text = getText(R.string.done)
            isAllCaps = false
            textSize = 16f
            typeface = Typeface.create(Typeface.DEFAULT, 600, false)
            setTextColor(getColor(R.color.accent))
            backgroundTintList = null
            stateListAnimator = null
            background = Glass.button(context)
            minHeight = dp(48)
            minWidth = dp(80)
            setPadding(dp(16), dp(6), dp(16), dp(6))
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(12) })
        root.addView(heading, MATCH_PARENT, WRAP_CONTENT)
        if (available && !compact) {
            root.addView(modePicker(), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(16)
            })
        }
        status = TextView(this).apply {
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(10), dp(4), dp(10))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(status, MATCH_PARENT, WRAP_CONTENT)
        measurement = TouchTestView(this, status.textSize).apply {
            background = Glass.panel(context)
            clipToOutline = true
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(measurement, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    private fun modePicker() = RadioGroup(this).apply {
        orientation = LinearLayout.HORIZONTAL
        isBaselineAligned = false
        background = Glass.pill(context)
        setPadding(dp(4), dp(4), dp(4), dp(4))
        val choices = if (canChooseRate) listOf(
            getString(R.string.test_system), getString(R.string.test_rate, 240),
            getString(R.string.test_rate, 480),
        ) else listOf(getString(R.string.test_system), getString(R.string.test_game))
        choices.forEachIndexed { i, label ->
            addView(RadioButton(this@TouchTestActivity).apply {
                id = View.generateViewId()
                buttonDrawable = null
                backgroundTintList = null
                isAllCaps = false
                isSaveEnabled = false
                text = label
                textSize = 15f
                gravity = Gravity.CENTER
                minHeight = dp(48)
                typeface = Typeface.create(Typeface.DEFAULT, 600, false)
                setPadding(dp(2), dp(4), dp(2), dp(4))
                setOnCheckedChangeListener { _, checked ->
                    setTextColor(getColor(if (checked) R.color.accent else R.color.note))
                    background = if (checked) Glass.pill(context, selected = true) else null
                }
                setOnClickListener {
                    if (resumed && request == null) startMeasurement()
                }
                setTextColor(getColor(R.color.note))
                background = null
            }, RadioGroup.LayoutParams(0, MATCH_PARENT, 1f))
        }
        check(getChildAt(if (!selection.enabled) 0 else if (selection.fast) 2 else 1).id)
        setOnCheckedChangeListener { group, id ->
            val i = group.indexOfChild(group.findViewById<View>(id))
            if (i >= 0) {
                selection = selection.copy(enabled = i != 0, fast = i == 2)
                if (resumed) startMeasurement()
            }
        }
    }

    private val checkDriver = object : Runnable {
        override fun run() {
            val current = request ?: return
            val ready = current.confirmed
            val failed = ready == false ||
                (ready == null && SystemClock.uptimeMillis() - started > 3000)
            val label = when {
                failed -> R.string.test_rejected
                ready != true -> R.string.test_waiting
                !selection.enabled -> if (canChooseRate) R.string.test_system_active else R.string.test_system
                canChooseRate -> R.string.test_game_active
                else -> R.string.test_game
            }
            val message = getText(label)
            if (status.text != message) {
                status.text = message
                status.setTextColor(getColor(if (failed) R.color.danger else R.color.note))
            }
            measurement.setReady(ready == true)
            if (failed) {
                // Do not leave an unconfirmed request pending if focus arrives later.
                request = null
                GameModeService.test(this@TouchTestActivity, null)
                return
            }
            status.postDelayed(this, if (ready == true) 500L else 125L)
        }
    }

    private fun startMeasurement() {
        status.removeCallbacks(checkDriver)
        measurement.setReady(false)
        if (!available) {
            status.setTextColor(getColor(R.color.note))
            status.text = getText(R.string.touch_unavailable)
            measurement.setReady(true)
            return
        }
        started = SystemClock.uptimeMillis()
        request = GameModeService.test(this, selection, canChooseRate)
        checkDriver.run()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("game", selection.enabled)
        outState.putBoolean("fast", selection.fast)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        startMeasurement()
    }

    override fun onPause() {
        resumed = false
        status.removeCallbacks(checkDriver)
        measurement.setReady(false)
        if (request != null) GameModeService.test(this, null)
        request = null
        super.onPause()
    }
}
