/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for Takt, 2026.
 */

package com.grewal.notgamemode

import android.content.Context
import android.content.SharedPreferences

class GamePrefs(context: Context) {
    private val prefs = context.createDeviceProtectedStorageContext()
        .getSharedPreferences(NAME, Context.MODE_PRIVATE)

    // Sleep policy is independent of the phone preset and saved per-app profiles.
    var screenOffEco: Boolean
        get() = prefs.getBoolean(KEY_SCREEN_OFF_ECO, false)
        set(value) = prefs.edit().putBoolean(KEY_SCREEN_OFF_ECO, value).apply()

    var skipEcoOnPower: Boolean
        get() = prefs.getBoolean(KEY_SKIP_ON_POWER, true)
        set(value) = prefs.edit().putBoolean(KEY_SKIP_ON_POWER, value).apply()

    val customPackages: Set<String>
        get() = prefs.getStringSet(KEY_CUSTOM, null).orEmpty().toSet()

    fun addCustom(pkg: String) {
        prefs.edit().putStringSet(KEY_CUSTOM, customPackages + pkg).apply()
    }

    fun unpin(pkg: String) {
        prefs.edit().putStringSet(KEY_CUSTOM, customPackages - pkg).apply()
    }

    fun visible(pkg: String, game: Boolean, pinned: Set<String> = customPackages) =
        game || pkg in pinned || mode(pkg) != INHERIT

    private val legacyThermal: String
        get() = prefs.getString("thermal_mode", null)?.takeIf { it in ProfilePolicy.global } ?: "auto"

    /** Read saved controls, including those hidden by Automatic or Use phone profile. */
    fun forApp(pkg: String): AppProfile {
        val thermal = prefs.getString("profile_$pkg", null) ?: if (pkg == DEVICE) legacyThermal else null
        val preset = if (prefs.getBoolean("expert_$pkg", false)) {
            prefs.getInt("expertpreset_$pkg", 1).coerceIn(1, 3)
        } else 0
        return AppProfile(
            thermal?.takeIf { it in thermalChoices(pkg) } ?: "auto",
            TouchOptions(
                prefs.getBoolean("enabled_$pkg", false),
                prefs.getBoolean("super_$pkg", true),
                preset,
                TouchFeatureManager.TUNING_RANGES.mapValues { (mode, range) ->
                    prefs.getInt("tune_${pkg}_$mode", range.def).coerceIn(range.min, range.max)
                },
            ),
            GpuRange(prefs.getInt("gpu_min_$pkg", 0), prefs.getInt("gpu_max_$pkg", 0)),
            prefs.getInt("kp_$pkg", 0).takeIf { it in 1..3 } ?: 0,
            prefs.getString("zen_$pkg", null)?.takeIf { it in ZenProfiles.choices } ?: "custom",
            if (pkg == DEVICE) 0 else prefs.getInt("fields_$pkg", 0) and Field.all,
        )
    }

    /** Older versions stored a single device thermal override. Keep it as a manual
     * phone default without silently introducing GPU, kernel or touch requests. */
    fun mode(pkg: String): String {
        val stored = prefs.getString(modeKey(pkg), null)
        if (stored == CONFIRMED_PLUS) return "plus"
        if (stored != null && stored in modes(pkg)) return stored
        if (pkg == DEVICE) return if (legacyThermal == "auto") "auto" else "custom"
        // Most launcher entries have no profile. Skip allocating their touch filters.
        if (!prefs.contains("zen_$pkg") && !hasManualData(pkg)) return INHERIT
        val saved = forApp(pkg)
        return if (saved.zen != "custom" || saved.thermal != "auto" || !saved.gpu.automatic ||
            saved.kernelMode != 0 || saved.touch.enabled) saved.zen else INHERIT
    }

    private fun hasManualData(pkg: String) = manualKeys.any { prefs.contains("${it}_$pkg") }

    // Keep pre-upgrade "plus" selections on the gaming scenario until the owner opts in.
    // Only the profile picker can create this value. No separate flag can outlive a mode change.
    fun plusConfirmed(pkg: String) = prefs.getString(modeKey(pkg), null) == CONFIRMED_PLUS

    fun confirmPlus(pkg: String) {
        prefs.edit().putString(modeKey(pkg), CONFIRMED_PLUS)
            .putString("zen_$pkg", "plus").apply()
    }

    fun choose(pkg: String, mode: String) {
        require(mode in modes(pkg))
        val edit = prefs.edit().putString(modeKey(pkg), mode)
        // Do not reinterpret old manual data, even if the user temporarily hid it.
        if (pkg != DEVICE && mode == "custom" && !hasManualData(pkg) &&
            prefs.getString("zen_$pkg", null) != "custom") {
            edit.putInt("fields_$pkg", Field.all)
        }
        if (mode in ZenProfiles.choices) edit.putString("zen_$pkg", mode)
        edit.apply()
    }

    /** Manual app profiles can inherit individual fields and still own their request. */
    fun owner(pkg: String?): String =
        if (pkg == null || pkg == DEVICE || mode(pkg) == INHERIT) DEVICE else pkg

    fun active(pkg: String?): AppProfile = selected(owner(pkg))

    fun selected(owner: String): AppProfile {
        val mode = mode(owner)
        if (mode == "auto") return AppProfile()
        val local = forApp(owner).copy(zen = mode)
        if (owner == DEVICE || mode != "custom" || local.inherited == 0) return local
        // Individual fields cannot inherit a guarded thermal lease. Keep its CPU/GPU
        // boosts out of manual profiles too, including when the phone is cooling.
        val base = selected(DEVICE)
        return local.copy(phone = if (base.zen == "plus" && plusConfirmed(DEVICE))
            base.copy(zen = "balanced") else base)
    }

    /** A slider updates live without rebuilding the other rows. Ignore only its map. */
    fun matches(pkg: String, saved: AppProfile): Boolean {
        if (mode(pkg) != saved.zen) return false
        val actual = selected(pkg)
        return actual.copy(touch = actual.touch.copy(values = saved.touch.values)) == saved
    }

    /** First customization starts with the active phone settings. Later toggles
     * bring back the app's previous filters, even when the local switch was off. */
    fun followTouch(pkg: String, saved: AppProfile, follow: Boolean): Boolean {
        if (pkg == DEVICE || saved.zen != "custom" || !matches(pkg, saved)) return false
        val local = forApp(pkg).following(Field.TOUCH, follow)
        val first = !follow && !prefs.getBoolean("local_touch_$pkg", false)
        update(pkg, if (first) local.copy(touch = saved.resolve(emptyList(), false).touch) else local)
        return true
    }

    /** Copy only controls the source profile actually uses. Keep the destination's
     * dormant manual choices when a preset or disabled control hides them. */
    fun copyProfile(source: String, destination: String, hardwarePreset: Boolean = true): Boolean {
        require(source != DEVICE && destination != DEVICE)
        if (source == destination) return false
        val selection = mode(source)
        if (selection == INHERIT || plusConfirmed(source)) return false

        val manual = selection == "custom"
        val from = forApp(source)
        val to = forApp(destination)
        val profile = if (!manual) to else from.copy(
            thermal = if (from.follows(Field.THERMAL)) to.thermal else from.thermal,
            gpu = GpuRange(
                if (from.follows(Field.MIN)) to.gpu.minHz else from.gpu.minHz,
                if (from.follows(Field.MAX)) to.gpu.maxHz else from.gpu.maxHz,
            ),
            kernelMode = if (from.follows(Field.KERNEL)) to.kernelMode else from.kernelMode,
        )
        val touch = if (from.follows(Field.TOUCH)) {
            to.touch
        } else if (!from.touch.enabled) {
            to.touch.copy(enabled = false)
        } else {
            val edge = TouchFeatureManager.TOUCH_EDGE_FILTER
            val filters = if (from.touch.preset == 0 || !hardwarePreset) from.touch.values
                else to.touch.values + (edge to from.touch.values.getValue(edge))
            from.touch.copy(fast = profile.touch.fast, values = filters)
        }
        save(destination, profile.copy(zen = selection, touch = touch), keepPlus = false)
        return true
    }

    fun update(pkg: String, profile: AppProfile) =
        save(pkg, profile, keepPlus = profile.zen == "plus" && plusConfirmed(pkg))

    private fun save(pkg: String, profile: AppProfile, keepPlus: Boolean) {
        require(profile.thermal in thermalChoices(pkg))
        require(profile.kernelMode in 0..3 && profile.zen in ZenProfiles.choices)
        require(profile.gpu.minHz >= 0 && profile.gpu.maxHz >= 0 &&
            (profile.gpu.maxHz == 0 || profile.gpu.minHz <= profile.gpu.maxHz ||
                (pkg != DEVICE && profile.inherited and (Field.MIN.bit or Field.MAX.bit) != 0)))
        val t = profile.touch
        val fields = when {
            pkg == DEVICE -> 0
            profile.zen != "custom" && profile.gpu.automatic && profile.thermal == "auto" &&
                profile.kernelMode == 0 && profile.inherited == 0 && !hasManualData(pkg) ->
                if (t.enabled) Field.all and Field.TOUCH.bit.inv() else Field.all
            else -> profile.inherited and Field.all
        }
        val edit = prefs.edit().putString("profile_$pkg", profile.thermal)
            .putString(modeKey(pkg), if (keepPlus) CONFIRMED_PLUS else profile.zen)
            .putInt("gpu_min_$pkg", profile.gpu.minHz)
            .putInt("gpu_max_$pkg", profile.gpu.maxHz)
            .putInt("kp_$pkg", profile.kernelMode)
            .putInt("fields_$pkg", fields)
            .putString("zen_$pkg", profile.zen)
            .putBoolean("enabled_$pkg", t.enabled)
            .putBoolean("super_$pkg", t.fast)
            .putBoolean("expert_$pkg", t.preset != 0)
            .putInt("expertpreset_$pkg", t.preset.coerceIn(1, 3))
        if (pkg != DEVICE && (fields and Field.TOUCH.bit == 0 ||
                (profile.zen != "custom" && t.enabled) ||
                (prefs.contains("enabled_$pkg") && !prefs.contains("fields_$pkg")))) {
            edit.putBoolean("local_touch_$pkg", true)
        }
        TouchFeatureManager.TUNING_RANGES.forEach { (mode, range) ->
            val value = t.values[mode] ?: range.def
            edit.putInt("tune_${pkg}_$mode", value.coerceIn(range.min, range.max))
        }
        edit.apply()
    }

    fun reset(pkg: String, remove: Boolean = false) {
        val e = prefs.edit()
        (manualKeys + listOf("expertpreset", "zen", "mode", "local_touch")).forEach {
            e.remove("${it}_$pkg")
        }
        TouchFeatureManager.TUNING_RANGES.keys.forEach { e.remove("tune_${pkg}_$it") }
        if (pkg == DEVICE) e.remove("thermal_mode")
        if (remove && pkg != DEVICE) e.putStringSet(KEY_CUSTOM, customPackages - pkg)
        e.apply()
    }

    fun observe(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.registerOnSharedPreferenceChangeListener(listener)

    fun forget(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.unregisterOnSharedPreferenceChangeListener(listener)

    companion object {
        const val NAME = "game_mode"
        // '@' cannot occur in Android package identifiers.
        const val DEVICE = "@phone"
        const val INHERIT = "inherit"
        fun modeKey(pkg: String) = "mode_$pkg"
        private val manualKeys = listOf("profile", "enabled", "super", "expert", "gpu_min", "gpu_max", "kp", "fields")
        private val presets = ZenProfiles.choices
        private val phoneModes = listOf("auto") + presets
        private val appModes = listOf(INHERIT) + presets
        fun modes(pkg: String) = if (pkg == DEVICE) phoneModes else appModes
        fun thermalChoices(pkg: String) =
            if (pkg == DEVICE) ProfilePolicy.global else ProfilePolicy.individual
        fun phoneChanged(key: String?) = key == null || key == "thermal_mode" ||
            key.endsWith("_$DEVICE") || key.startsWith("tune_${DEVICE}_")
        private const val CONFIRMED_PLUS = "plus_confirmed_v1"
        private const val KEY_CUSTOM = "custom_packages"
        private const val KEY_SCREEN_OFF_ECO = "screen_off_eco_$DEVICE"
        private const val KEY_SKIP_ON_POWER = "skip_eco_on_power_$DEVICE"
    }
}
