/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for Takt, 2026.
 */

package com.grewal.notgamemode

/** Per-app thermal settings never imply a touch request, or vice versa. */
object ProfilePolicy {
    val global = listOf("auto", "eco", "normal", "game")
    val individual = global + listOf("video", "navigation", "camera")

    fun resolve(app: String, detected: () -> Int): Int = when (app) {
        "eco" -> ThermalProfile.ECO
        "normal" -> ThermalProfile.NORMAL
        "game" -> ThermalProfile.GAME
        "video" -> ThermalProfile.VIDEO
        "navigation" -> ThermalProfile.NAVIGATION
        "camera" -> ThermalProfile.CAMERA
        else -> detected()
    }
}

data class TouchOptions(
    val enabled: Boolean = false,
    val fast: Boolean = true,
    val preset: Int = 0,
    val values: Map<Int, Int> = emptyMap(),
)

/** Stable bits in the per-app preference. An absent preference stays local on upgrade. */
enum class Field(val bit: Int) {
    THERMAL(1), MIN(2), MAX(4), KERNEL(8), TOUCH(16);

    companion object {
        val all = entries.fold(0) { bits, field -> bits or field.bit }
    }
}

data class AppProfile(
    val thermal: String = "auto",
    val touch: TouchOptions = TouchOptions(),
    val gpu: GpuRange = GpuRange(),
    val kernelMode: Int = 0,
    val zen: String = "custom",
    val inherited: Int = 0,
    // Attached by selected() for manual overrides only, never serialized or copied.
    val phone: AppProfile? = null,
) {
    fun follows(field: Field) = zen == "custom" && (inherited and field.bit) != 0

    fun following(field: Field, enabled: Boolean): AppProfile = copy(
        inherited = if (enabled) inherited or field.bit else inherited and field.bit.inv()
    )

    val needsTable: Boolean get() = zen == "eco" || zen == "plus" ||
        ((follows(Field.MIN) || follows(Field.MAX)) &&
            (phone?.zen == "eco" || phone?.zen == "plus"))

    fun resolve(levels: List<Int>, hasKProfile: Boolean): AppProfile {
        val local = ZenProfiles.resolve(this, levels, hasKProfile)
        if (zen != "custom" || inherited == 0 || phone == null) return local
        val base = ZenProfiles.resolve(phone, levels, hasKProfile)
        val floor = if (follows(Field.MIN)) base.gpu.minHz else gpu.minHz
        val cap = if (follows(Field.MAX)) base.gpu.maxHz else gpu.maxHz
        // A later change to the phone can invalidate a previously legal pair.
        // Always respect the cap and keep the saved floor for when it fits again.
        return copy(
            thermal = if (follows(Field.THERMAL)) base.thermal else thermal,
            gpu = GpuRange(if (cap != 0 && floor > cap) 0 else floor, cap),
            kernelMode = if (follows(Field.KERNEL)) base.kernelMode else kernelMode,
            touch = if (follows(Field.TOUCH)) base.touch else touch,
        )
    }

    val saving: Boolean get() = zen == "eco" || (zen == "custom" && thermal == "eco")
}
