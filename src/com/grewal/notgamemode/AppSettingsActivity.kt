/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for Takt, 2026.
 */

package com.grewal.notgamemode

import android.content.Intent
import android.widget.Toast
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.os.Bundle
import com.grewal.notgamemode.TouchFeatureManager as Touch

class AppSettingsActivity : ProfileActivity() {
    private lateinit var pkg: String
    private val phone get() = pkg == GamePrefs.DEVICE
    private val balancedBase get() = !phone && prefs.plusConfirmed(GamePrefs.DEVICE)
    private val followLabel get() = if (balancedBase) R.string.use_base else R.string.inherit
    private fun fromBase(label: String) = getString(
        if (balancedBase) R.string.base_label else R.string.device_default_label, label)
    private var app: ApplicationInfo? = null
    private lateinit var name: String
    private val copySources by lazy {
        intent.getStringArrayListExtra(EXTRA_SOURCES).orEmpty().filter {
            it != pkg && it != GamePrefs.DEVICE && prefs.mode(it) != GamePrefs.INHERIT &&
                !prefs.plusConfirmed(it)
        }
    }
    private val changed = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        // Redrawing on every device slider event would interrupt a drag.
        if (key == GamePrefs.modeKey(pkg) || (!phone && GamePrefs.phoneChanged(key))) render()
    }
    private val controls = linkedMapOf(
        Touch.TOUCH_UP_THRESHOLD to R.string.release,
        Touch.TOUCH_TOLERANCE to R.string.jitter,
        Touch.TOUCH_AIM_SENSITIVITY to R.string.aim,
        Touch.TOUCH_TAP_STABILITY to R.string.tap,
        Touch.TOUCH_EDGE_FILTER to R.string.edge,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pkg = intent.getStringExtra(EXTRA_PACKAGE) ?: return finish()
        if (phone) {
            name = getString(R.string.phone_profile)
        } else {
            val info = runCatching { packageManager.getApplicationInfo(pkg, 0) }.getOrNull()
                ?: return finish()
            app = info
            name = info.loadLabel(packageManager).toString()
        }
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing) return
        prefs.observe(changed)
        render()
    }

    override fun onPause() {
        prefs.forget(changed)
        super.onPause()
    }

    private fun update(value: AppProfile, redraw: Boolean = true) {
        if (prefs.mode(pkg) != value.zen) {
            render()
            return
        }
        prefs.update(pkg, value)
        if (redraw) render()
    }

    private fun render(): Unit = rebuild {
        header(name, app?.loadIcon(packageManager))
        val mode = prefs.mode(pkg)
        val state = QualcommGpu.state()
        section(R.string.performance)
        val main = card()
        main.modePicker(pkg, name)
        when (mode) {
            "auto" -> hint(getText(R.string.phone_auto_hint))
            GamePrefs.INHERIT -> hint(getString(R.string.inherit_hint,
                selectedLabel(GamePrefs.DEVICE)))
            else -> {
                val saved = prefs.selected(pkg)
                val actual = performance(saved, main, state)
                touchControls(saved, actual)
            }
        }
        actions(state != null)
    }

    private fun touchControls(saved: AppProfile, profile: AppProfile) {
        val touch = profile.touch
        section(R.string.touch)
        if (SysfsTouchBackend.canSetGameMode()) {
            val options = card()
            if (!phone && saved.zen == "custom") {
                val inherited = saved.follows(Field.TOUCH)
                options.toggle(followLabel, inherited) { usePhone ->
                    prefs.followTouch(pkg, saved, usePhone)
                    render()
                }
                if (inherited) {
                    options.row(getText(R.string.touch_enabled), getText(
                        if (touch.enabled) R.string.read_on else R.string.read_off))
                    return
                }
            }
            options.toggle(R.string.touch_enabled, touch.enabled, R.drawable.gp_touch) { enabled ->
                if (prefs.mode(pkg) != saved.zen) return@toggle
                val p = prefs.forApp(pkg)
                update(p.copy(touch = p.touch.copy(enabled = enabled)))
            }
            if (touch.enabled) {
                if (SysfsTouchBackend.reportMode() in 0..1) {
                    val rates = listOf(240, 480).map { getString(R.string.test_rate, it) }
                    val index = if (touch.fast) 1 else 0
                    val title = getText(R.string.touch_report)
                    if (profile.zen != "custom") options.row(title, rates[index])
                    else options.row(title, rates[index]) {
                        select(R.string.touch_report, rates, index) { selected ->
                            if (!current(saved)) return@select
                            val p = prefs.forApp(pkg)
                            update(p.copy(touch = p.touch.copy(fast = selected == 1)))
                        }
                    }
                }
                val supported = SysfsTouchBackend.filters().keys
                val expert = Touch.TOUCH_EXPERT_MODE in supported
                if (expert) {
                    val presets = listOf(getString(R.string.manual)) +
                        (1..3).map { getString(R.string.preset_number, it) }
                    options.row(getText(R.string.preset), presets[touch.preset]) {
                        select(R.string.preset, presets, touch.preset) { preset ->
                            if (prefs.mode(pkg) != saved.zen) return@select
                            val p = prefs.forApp(pkg)
                            update(p.copy(touch = p.touch.copy(preset = preset)))
                        }
                    }
                }
                val filters = controls.filterKeys { id ->
                    id in supported && (!expert || touch.preset == 0 || id == Touch.TOUCH_EDGE_FILTER)
                }
                if (filters.isNotEmpty()) {
                    section(R.string.sensitivity)
                    val group = card()
                    filters.forEach { (id, text) ->
                        val range = Touch.TUNING_RANGES.getValue(id)
                        group.slider(text, touch.values.getValue(id), range.max) { value ->
                            if (prefs.mode(pkg) != saved.zen) return@slider
                            val p = prefs.forApp(pkg)
                            update(p.copy(touch = p.touch.copy(
                                values = p.touch.values + (id to value)
                            )), redraw = false)
                        }
                    }
                }
                card(18).row(getText(R.string.test_profile), icon = getDrawable(R.drawable.gp_test)) {
                    startActivity(Intent(this, TouchTestActivity::class.java)
                        .putExtra(EXTRA_PACKAGE, pkg))
                }
            }
        } else hint(getText(R.string.touch_unavailable))
    }

    private fun actions(hasGpu: Boolean) {
        val actions = card(22)
        if (!phone && copySources.isNotEmpty() &&
            (hasGpu || copySources.any { prefs.mode(it) != "plus" })) {
            actions.row(getText(R.string.copy), color = R.color.accent) { copyFromApp() }
        }
        val reset = if (phone) R.string.reset_phone else R.string.reset
        actions.row(getText(reset), color = R.color.accent, chevron = false) {
            val question = if (phone) getString(R.string.reset_phone_question)
                else getString(R.string.app_reset_question, name)
            confirm(question, R.string.reset_yes) {
                prefs.reset(pkg)
                render()
            }
        }
        if (!phone && pkg in prefs.customPackages) {
            actions.row(getText(R.string.unpin), color = R.color.accent, chevron = false) {
                prefs.unpin(pkg)
                finish()
            }
        }
    }

    private fun current(saved: AppProfile): Boolean {
        if (prefs.matches(pkg, saved)) return true
        render()
        return false
    }

    private fun performance(saved: AppProfile, main: android.widget.LinearLayout,
                            state: GpuState?): AppProfile {
        val kernel = KProfile.read()
        val levels = state?.levels.orEmpty()
        val manual = saved.zen == "custom"
        val profile = saved.resolve(levels, kernel != null)
        val hasThermal = ThermalProfile.isAvailable()
        val guarded = saved.zen == "plus" && prefs.plusConfirmed(pkg)
        if (guarded) {
            main.row(getText(R.string.profile), getText(R.string.danger), getDrawable(R.drawable.gp_danger))
            if (!hasThermal) hint(getText(R.string.thermal_unavailable))
        } else if (hasThermal) {
            val title = getText(R.string.profile)
            val label = getString(modeLabel(profile.thermal))
            val value = if (saved.follows(Field.THERMAL)) fromBase(label)
                else label
            if (manual) main.row(title, value, getDrawable(R.drawable.gp_power)) {
                val choices = if (phone) GamePrefs.thermalChoices(pkg)
                    else listOf(GamePrefs.INHERIT) + GamePrefs.thermalChoices(pkg)
                val selected = if (saved.follows(Field.THERMAL)) GamePrefs.INHERIT else profile.thermal
                val labels = choices.map {
                    getString(if (it == GamePrefs.INHERIT) followLabel else modeLabel(it))
                }
                select(R.string.profile, labels, choices.indexOf(selected)) { index ->
                    if (!current(saved)) return@select
                    val selection = choices[index]
                    val follow = selection == GamePrefs.INHERIT
                    val next = prefs.forApp(pkg).following(Field.THERMAL, follow)
                    update(if (follow) next else next.copy(thermal = selection))
                }
            } else main.row(title, value, getDrawable(R.drawable.gp_power))
        } else hint(getText(R.string.thermal_unavailable))
        if (kernel != null) {
            val choices = kernelModeLabels()
            val title = getText(R.string.kp)
            val follow = saved.follows(Field.KERNEL)
            val value = if (follow) fromBase(choices[profile.kernelMode])
                else choices[profile.kernelMode]
            val icon = getDrawable(R.drawable.gp_kprofile)
            if (manual) main.row(title, value, icon) {
                val labels = if (phone) choices else listOf(getString(followLabel)) + choices
                val offset = if (phone) 0 else 1
                select(R.string.kp, labels, if (follow) 0 else profile.kernelMode + offset) { index ->
                    if (!current(saved)) return@select
                    val next = prefs.forApp(pkg).following(Field.KERNEL, index < offset)
                    update(if (index < offset) next else next.copy(kernelMode = index - offset))
                }
            } else main.row(title, choices[profile.kernelMode], icon)
        }
        val range = profile.gpu
        if (!manual && !range.automatic) {
            val lower = range.minHz > 0
            main.row(getText(if (lower) R.string.gpu_floor else R.string.gpu_ceiling),
                freq(if (lower) range.minHz else range.maxHz), getDrawable(R.drawable.gp_gpu))
        }
        if (guarded) {
            hint(getText(R.string.danger_caption))
            if (!phone) GameModeService.lastAppPlus?.takeIf { it.first == pkg }?.let {
                hint(getString(R.string.last_plus_state, getString(plusLabel(it.second))))
            }
        } else if (profile.zen == "plus") {
            // This saved profile predates the first explicit Danger confirmation.
            main.row(getText(R.string.danger_enable), icon = getDrawable(R.drawable.gp_danger),
                color = R.color.danger) { confirmPlus(pkg, name) }
            if (state != null) hint(getText(R.string.zen_plus_hint))
        } else if (manual && balancedBase && saved.inherited != 0) {
            hint(getText(R.string.manual_base))
        } else if (manual && hasThermal && profile.thermal == "auto") {
            hint(getText(R.string.zen_hint))
        }
        if (kernel != null && profile.saving && profile.kernelMode == 3) {
            hint(getText(R.string.saving_hint))
        }
        if (state == null) {
            if (manual || profile.zen == "plus" || profile.zen == "eco") {
                hint(getText(if (profile.zen == "plus" && !guarded) R.string.plus_fallback else R.string.gpu_unavailable))
            }
            return profile
        }
        if (manual) manualGraphics(saved, profile, levels)
        if (manual && phone && range.minHz != 0 && !profile.saving) hint(getText(R.string.phone_boost_hint))
        val last = if (phone) PerformanceController.lastPhone else PerformanceController.lastApp
        if (last != null && last.result in listOf(GpuResult.REJECTED, GpuResult.CONFLICT,
                GpuResult.UNAVAILABLE, GpuResult.PAUSED) && last.matches(pkg, profile) && range.valid(levels) &&
            !(profile.saving && range.minHz > 0)) {
            hint(getString(R.string.gpu_state) + " · " + getString(gpuResult(last.result)))
        }
        return profile
    }

    private fun manualGraphics(saved: AppProfile, profile: AppProfile, levels: List<Int>) {
        section(R.string.gpu)
        val graphics = card()
        val range = profile.gpu
        val base = saved.phone?.resolve(levels, false)?.gpu ?: GpuRange()
        val floor = if (saved.follows(Field.MIN)) base.minHz else saved.gpu.minHz
        val conflict = range.maxHz != 0 && floor > range.maxHz
        fun save(next: AppProfile) {
            if (!current(saved)) return
            if (QualcommGpu.state()?.levels != levels) { render(); return }
            update(next.copy(phone = null, touch = prefs.forApp(pkg).touch))
        }
        fun bound(minimum: Boolean) {
            val id = if (minimum) R.string.gpu_min else R.string.gpu_max
            val field = if (minimum) Field.MIN else Field.MAX
            val hz = if (minimum) floor else range.maxHz
            val inherited = saved.follows(field)
            val value = if (inherited) fromBase(freq(hz)) else freq(hz)
            val paused = minimum && hz != 0 && (profile.saving || conflict)
            val caption = if (paused) getString(R.string.gpu_paused_value, value) else value
            if (minimum && phone && profile.saving && hz == 0) {
                graphics.row(getText(id), caption)
                return
            }
            graphics.row(getText(id), caption) {
                val clocks = range.choices(levels, minimum, profile.saving)
                val options = if (phone) clocks else listOf(-1) + clocks
                val labels = options.map { if (it == -1) getString(followLabel) else freq(it) }
                select(id, labels, options.indexOf(if (inherited) -1 else hz)) { index ->
                    val chosen = options[index]
                    val follow = chosen == -1
                    val next = saved.following(field, follow)
                    val local = when {
                        follow -> saved.gpu
                        minimum -> saved.gpu.copy(minHz = chosen)
                        else -> saved.gpu.copy(maxHz = chosen)
                    }
                    val cap = if (follow) base.maxHz else chosen
                    if (!minimum && !saved.follows(Field.MIN) && saved.gpu.conflictsWithMinimum(cap)) {
                        val message = getString(R.string.gpu_lower_question, freq(cap), freq(floor))
                        confirm(message, R.string.gpu_apply) {
                            save(next.copy(gpu = local.copy(minHz = 0)))
                        }
                    } else save(next.copy(gpu = local))
                }
            }
        }
        bound(true)
        bound(false)
        if (phone && !range.automatic) {
            graphics.row(getText(R.string.gpu_reset), color = R.color.accent, chevron = false) {
                save(saved.copy(gpu = GpuRange()))
            }
        } else if (!phone && (!saved.follows(Field.MIN) || !saved.follows(Field.MAX))) {
            val restore = if (balancedBase) R.string.gpu_base else R.string.gpu_inherit
            graphics.row(getText(restore), color = R.color.accent, chevron = false) {
                save(saved.following(Field.MIN, true).following(Field.MAX, true))
            }
        }
        val note = when {
            !range.valid(levels) -> R.string.gpu_old
            conflict -> R.string.gpu_inherited_conflict
            profile.saving -> R.string.gpu_eco_hint
            else -> null
        }
        note?.let { hint(getText(it)) }
    }

    private fun copyFromApp() {
        val hasGpu = QualcommGpu.state() != null
        val apps = copySources.mapNotNull { key ->
            val mode = prefs.mode(key)
            if (mode == GamePrefs.INHERIT || prefs.plusConfirmed(key) || (mode == "plus" && !hasGpu)) return@mapNotNull null
            val label = runCatching {
                packageManager.getApplicationInfo(key, 0).loadLabel(packageManager).toString()
            }.getOrNull() ?: return@mapNotNull null
            Triple(key, label, selectedLabel(key))
        }
        if (apps.isEmpty()) {
            Toast.makeText(this, R.string.empty, Toast.LENGTH_SHORT).show()
            return
        }
        val labels = apps.map { (_, label, mode) -> "$label · $mode" }
        select(R.string.copy, labels, -1) { which ->
            val (key, source, mode) = apps[which]
            confirm(getString(R.string.copy_question, source, mode), R.string.copy_yes) {
                if (prefs.mode(key) == "plus" && QualcommGpu.state() == null) {
                    Toast.makeText(this, R.string.gpu_unavailable, Toast.LENGTH_SHORT).show()
                } else if (prefs.copyProfile(key, pkg,
                        Touch.TOUCH_EXPERT_MODE in SysfsTouchBackend.filters())) render()
            }
        }
    }

    companion object {
        const val EXTRA_PACKAGE = "package"
        const val EXTRA_SOURCES = "sources"
    }
}
