/*
 * SPDX-License-Identifier: Apache-2.0
 * Takt, 2026.
 */

package com.grewal.notgamemode

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import java.io.File

/** The foreground monitor serializes profile changes, screen events and thermal callbacks. */
class PerformanceController(
    private val context: Context,
    private val driver: GpuDriver = QualcommGpu(context),
    private val node: KernelNode = KProfile,
) {
    private val gpu = GpuSession(driver)
    private val kernel by lazy {
        val journal = if (node === KProfile) {
            val storage = context.createDeviceProtectedStorageContext()
            KernelJournal(File(storage.noBackupFilesDir, "kprofile-restore")) {
                Settings.Global.getInt(storage.contentResolver, Settings.Global.BOOT_COUNT, -1)
            }
        } else null
        KernelSession(node, journal)
    }

    fun update(saved: AppProfile, owner: String,
               now: Long = SystemClock.elapsedRealtime()): AppProfile {
        // Resolve and verify against the same hardware snapshot.
        val snapshot = if (saved.needsTable) driver.read() else null
        val hasKernel = (saved.zen != "custom" || saved.follows(Field.KERNEL)) && node.read() != null
        val profile = saved.resolve(snapshot?.levels.orEmpty(), hasKernel)
        val bounds = profile.gpu
        val wantsSpeed = bounds.minHz != 0 || profile.kernelMode == 3
        val canRaise = wantsSpeed && !profile.saving && QualcommGpu.canBoost(context)
        // Editing touch alone must not replace the phone's GPU or kernel request.
        val gpuOwner = if (saved.follows(Field.MIN) && saved.follows(Field.MAX))
            GamePrefs.DEVICE else owner
        val kernelOwner = if (saved.follows(Field.KERNEL)) GamePrefs.DEVICE else owner
        val result = if (saved.needsTable && snapshot == null) gpu.unavailable(gpuOwner, now)
            else gpu.update(gpuOwner, bounds, now, canRaise, snapshot)
        if (gpuOwner != owner && result != GpuResult.CONFIRMED) lastPhone = null
        if (result != GpuResult.SYSTEM) {
            val status = if (result == GpuResult.CONFIRMED && bounds.minHz > 0 && !canRaise) {
                GpuResult.PAUSED
            } else result
            val feedback = Feedback(owner, status, bounds, profile.zen, profile.thermal)
            if (owner == GamePrefs.DEVICE) lastPhone = feedback else lastApp = feedback
            last = feedback
        } else {
            if (lastPhone?.pkg == owner) lastPhone = null
            if (lastApp?.pkg == owner) lastApp = null
            if (last?.pkg == owner) last = null
        }
        kernel.update(kernelOwner, if (profile.kernelMode == 3 && !canRaise) 0 else profile.kernelMode)
        return profile
    }

    fun clear(now: Long? = null, screenOffEco: Boolean = false): Boolean {
        // Screen-off Eco never acquires a GPU handle or needs a renewal timer.
        val released = runCatching { gpu.clear(now) }.getOrDefault(false)
        val restored = if (screenOffEco) kernel.screenOff() else kernel.clear()
        lastPhone = null
        lastApp = null
        last = null
        return released && restored
    }

    data class Feedback(val pkg: String, val result: GpuResult, val requested: GpuRange,
                        val mode: String, val thermal: String) {
        fun matches(owner: String, profile: AppProfile) =
            pkg == owner && !requested.automatic && requested == profile.gpu &&
                mode == profile.zen && thermal == profile.thermal
    }

    companion object {
        @Volatile var lastPhone: Feedback? = null
            private set
        @Volatile var lastApp: Feedback? = null
            private set
        @Volatile var last: Feedback? = null
            private set
    }
}
