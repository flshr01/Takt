/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for Takt, 2026.
 */

package com.grewal.notgamemode

import android.util.Log
import java.io.File

object SysfsTouchBackend : TouchBackend {

    private const val TAG = "GameModeSysfsBackend"

    private const val BASE = "/sys/devices/virtual/touch/touch_dev"
    private const val NODE_FILTERS = "$BASE/touch_filters"
    private const val NODE_GAME_MODE = "$BASE/game_mode"
    private const val NODE_SAMPLE_RATE = "$BASE/bump_sample_rate"

    private val FILTER_IDS =
        mapOf(
            TouchFeatureManager.TOUCH_UP_THRESHOLD to 0,
            TouchFeatureManager.TOUCH_TOLERANCE to 1,
            TouchFeatureManager.TOUCH_AIM_SENSITIVITY to 2,
            TouchFeatureManager.TOUCH_TAP_STABILITY to 3,
            TouchFeatureManager.TOUCH_EDGE_FILTER to 4,
            TouchFeatureManager.TOUCH_PANEL_ORIENTATION to 5,
            TouchFeatureManager.TOUCH_EXPERT_MODE to 6,
        )

    private val FILTER_ROW = Regex("""\[(\d+)]:[ \t]*(-?\d+)(?=\s|$)""")

    private fun reportAvailable() = File(NODE_SAMPLE_RATE).canWrite()

    override fun isAvailable(): Boolean =
        runCatching { File(NODE_FILTERS).canWrite() && File(NODE_GAME_MODE).canWrite() }
            .onFailure { e -> Log.e(TAG, "failed to probe touch nodes", e) }
            .getOrDefault(false)

    override fun setModeValue(mode: Int, value: Int) {
        val success = when (mode) {
            TouchFeatureManager.TOUCH_GAME_MODE -> write(NODE_GAME_MODE, value.toString())
            TouchFeatureManager.TOUCH_SUPER_REPORT -> write(NODE_SAMPLE_RATE, value.toString())
            else -> {
                val filter =
                    FILTER_IDS[mode]
                        ?: run {
                            Log.w(TAG, "mode $mode has no sysfs node, ignoring")
                            return
                        }
                write(NODE_FILTERS, "$filter $value")
            }
        }
        check(success) { "Driver did not accept mode $mode" }
    }

    override fun gameMode() = readInt(NODE_GAME_MODE)

    fun canSetGameMode() = isAvailable() && gameMode() in 0..1

    fun reportMode() = if (reportAvailable()) readInt(NODE_SAMPLE_RATE) else null

    // The settings screen can show individual filters even on a partial panel.
    fun filters() = read(NODE_FILTERS)?.let(::parseFilters).orEmpty()

    internal fun parseFilters(data: String): Map<Int, Int> {
        val rows = FILTER_ROW.findAll(data).mapNotNull {
            val id = it.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            val value = it.groupValues[2].toIntOrNull() ?: return@mapNotNull null
            id to value
        }.toMap()
        return FILTER_IDS.mapNotNull { (mode, id) ->
            rows[id]?.takeIf { TouchFeatureManager.valid(mode, it) }?.let { mode to it }
        }.toMap()
    }

    override fun snapshot(): Map<Int, Int> {
        // The driver exposes all filters in one read. Do not combine two panel states.
        val data = read(NODE_FILTERS) ?: return emptyMap()
        val values = parseFilters(data).toMutableMap()
        val expert = TouchFeatureManager.TOUCH_EXPERT_MODE
        // Tuning 0..3 clears the preset. Defer a truncated snapshot, but accept a
        // panel explicitly reporting that the preset selector is unsupported.
        if (values[expert] !in 0..3 && !data.contains("[06]: unsupported")) return emptyMap()
        values[TouchFeatureManager.TOUCH_GAME_MODE] = gameMode() ?: return emptyMap()
        if (reportAvailable()) {
            val report = readInt(NODE_SAMPLE_RATE) ?: return emptyMap()
            if (report !in 0..1) return emptyMap()
            values[TouchFeatureManager.TOUCH_SUPER_REPORT] = report
        }
        return values
    }

    private fun readInt(path: String): Int? = read(path)?.trim()?.toIntOrNull()

    private fun read(path: String): String? =
        runCatching { File(path).readText() }
            .onFailure { e -> Log.e(TAG, "failed to read $path", e) }
            .getOrNull()

    private fun write(path: String, value: String): Boolean =
        runCatching { File(path).writeText(value) }
            .onFailure { e -> Log.e(TAG, "failed to write \"$value\" to $path", e) }
            .isSuccess
}
