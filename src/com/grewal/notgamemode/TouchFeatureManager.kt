/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for Takt, 2026.
 */

package com.grewal.notgamemode

object TouchFeatureManager {
    const val TOUCH_GAME_MODE = 0
    const val TOUCH_UP_THRESHOLD = 2
    const val TOUCH_TOLERANCE = 3
    const val TOUCH_AIM_SENSITIVITY = 4
    const val TOUCH_TAP_STABILITY = 5
    const val TOUCH_EXPERT_MODE = 6
    const val TOUCH_EDGE_FILTER = 7
    const val TOUCH_PANEL_ORIENTATION = 8
    const val TOUCH_SUPER_REPORT = 202

    data class ModeRange(val min: Int, val max: Int, val def: Int)

    val TUNING_RANGES =
        linkedMapOf(
            TOUCH_UP_THRESHOLD to ModeRange(0, 4, 3),
            TOUCH_TOLERANCE to ModeRange(0, 4, 2),
            TOUCH_AIM_SENSITIVITY to ModeRange(0, 4, 2),
            TOUCH_TAP_STABILITY to ModeRange(0, 4, 2),
            TOUCH_EDGE_FILTER to ModeRange(0, 3, 2),
        )

    val modes = TUNING_RANGES.keys + listOf(
        TOUCH_GAME_MODE, TOUCH_SUPER_REPORT, TOUCH_PANEL_ORIENTATION, TOUCH_EXPERT_MODE,
    )

    fun valid(mode: Int, value: Int): Boolean = when (mode) {
        TOUCH_GAME_MODE, TOUCH_SUPER_REPORT -> value in 0..1
        TOUCH_PANEL_ORIENTATION, TOUCH_EXPERT_MODE -> value in 0..3
        else -> TUNING_RANGES[mode]?.let { value in it.min..it.max } == true
    }
}
