/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for Takt, 2026.
 */

package com.grewal.notgamemode

interface TouchBackend {
    fun isAvailable(): Boolean
    fun gameMode(): Int?
    fun snapshot(): Map<Int, Int>
    fun setModeValue(mode: Int, value: Int)
}
