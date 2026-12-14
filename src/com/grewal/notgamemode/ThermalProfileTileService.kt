/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for Takt, 2026.
 */

package com.grewal.notgamemode

import android.app.PendingIntent
import android.content.Intent
import android.content.SharedPreferences
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class ThermalProfileTileService : TileService() {
    private val preferences by lazy { GamePrefs(this) }
    private val changed = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (GamePrefs.phoneChanged(key)) updateTile()
    }

    override fun onStartListening() {
        super.onStartListening()
        preferences.observe(changed)
        updateTile()
    }

    override fun onStopListening() {
        preferences.forget(changed)
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val mode = preferences.mode(GamePrefs.DEVICE)
        when {
            GameModeService.plusState == PlusStatus.ACTIVE && GameModeService.danger.armed() ->
                GameModeService.stopDanger(this)
            mode == "plus" || GameModeService.plusState != null -> {
                // An inactive or suspended Plus is still selected. Never cycle past it
                // and discard consent, or accidentally change the unrelated phone mode.
                val open = Intent(this, GameModeActivity::class.java)
                startActivityAndCollapse(PendingIntent.getActivity(this, 0, open,
                    PendingIntent.FLAG_IMMUTABLE))
            }
            else -> {
                val modes = GamePrefs.modes(GamePrefs.DEVICE).filterNot { it == "plus" }
                val next = modes[(modes.indexOf(mode) + 1) % modes.size]
                preferences.choose(GamePrefs.DEVICE, next)
                startService(Intent(this, GameModeService::class.java))
            }
        }
        updateTile()
    }

    private fun updateTile() {
        val tile = qsTile ?: return
        val mode = preferences.mode(GamePrefs.DEVICE)
        val state = GameModeService.plusState
        tile.label = getString(R.string.qs_thermal_tile_label)
        tile.subtitle = getString(when {
            state == PlusStatus.ACTIVE -> R.string.danger_stop
            state != null || mode == "plus" -> R.string.open_takt
            else -> zenLabel(mode)
        })
        tile.state = if (state == PlusStatus.ACTIVE || (state == null && mode != "auto"))
            Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }
}
