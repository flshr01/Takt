/*
 * SPDX-License-Identifier: Apache-2.0
 * Takt, 2026.
 */

package com.grewal.notgamemode

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import com.grewal.notgamemode.TouchFeatureManager as Touch

/** Called on the service worker. Device-protected storage is available before unlock. */
fun createTouchSession(context: Context): TouchSession {
    val storage = context.createDeviceProtectedStorageContext()
    val prefs = storage.getSharedPreferences("touch_recovery", Context.MODE_PRIVATE)
    val boot = Settings.Global.getInt(storage.contentResolver, Settings.Global.BOOT_COUNT, -1)
    return TouchSession(recovery = TouchRecovery(prefs, boot))
}

internal class TouchRecovery(
    private val prefs: SharedPreferences,
    private val boot: Int,
) : TouchJournal {
    override fun load(): TouchLease? {
        // Driver state is not carried across boots. Never restore stale settings.
        if (boot < 0 || prefs.getInt("boot", -1) != boot) return null
        val before = mutableMapOf<Int, Int>()
        val requested = mutableMapOf<Int, Int>()
        val previous = mutableMapOf<Int, Int>()
        for (mode in Touch.modes) {
            val initial = prefs.getInt("initial_$mode", -1)
            val goal = prefs.getInt("goal_$mode", -1)
            val prior = prefs.getInt("previous_$mode", -1)
            if (Touch.valid(mode, initial)) {
                before[mode] = initial
                if (Touch.valid(mode, goal)) requested[mode] = goal
                if (Touch.valid(mode, prior)) previous[mode] = prior
            }
        }
        if (requested[Touch.TOUCH_GAME_MODE] != 1) return null
        return TouchLease(before, requested, previous)
    }

    override fun store(lease: TouchLease?): Boolean {
        if (boot < 0) return false
        val edit = prefs.edit().clear()
        if (lease != null) {
            edit.putInt("boot", boot)
            for ((mode, value) in lease.before) edit.putInt("initial_$mode", value)
            for ((mode, value) in lease.requested) edit.putInt("goal_$mode", value)
            for ((mode, value) in lease.previous) edit.putInt("previous_$mode", value)
        }
        // Never send the first command before the rollback data is on disk.
        return edit.commit()
    }
}
