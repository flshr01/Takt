/*
 * SPDX-License-Identifier: Apache-2.0
 * Takt, 2026.
 */

package com.grewal.notgamemode

import android.content.Context
import android.os.PowerManager
import java.io.File

/** Platform-signed system app. Qualcomm perfd arbitrates these IDs with other clients. */
class QualcommGpu(private val context: Context) : GpuDriver {
    private var client: Any? = null

    override fun read() = state()

    override fun acquire(ms: Int, values: IntArray): Boolean {
        val methods = api ?: return false
        val renewing = client != null
        // One BoostFramework object retains its own handle across renewals.
        val perf = client ?: methods.constructor.newInstance(context.applicationContext)
            .also { client = it }
        try {
            if ((methods.acquire.invoke(perf, ms, values) as Int) > 0) return true
        } catch (e: Exception) {
            if (!renewing) runCatching { release() }
            throw e
        }
        // Qualcomm overwrites mHandle with the result even on failed renewal.
        // Releasing that non-positive handle cannot confirm the old lease ended.
        check(!renewing) { "Previous Qualcomm GPU handle was lost" }
        runCatching { release() }
        return false
    }

    override fun release() {
        val perf = client ?: return
        client = null
        check(api?.release?.invoke(perf) == 0) { "Qualcomm GPU release was not acknowledged" }
    }

    private class Methods(type: Class<*>) {
        val constructor = type.getConstructor(Context::class.java)
        val acquire = type.getMethod("perfLockAcquire", Integer.TYPE, IntArray::class.java)
        val release = type.getMethod("perfLockRelease")
    }

    companion object {
        private const val PATH =
            "/sys/devices/platform/soc/3d00000.qcom,kgsl-3d0/kgsl/kgsl-3d0"
        private val api by lazy {
            runCatching { Methods(Class.forName("android.util.BoostFramework")) }.getOrNull()
        }

        fun state(): GpuState? {
            if (api == null) return null
            return runCatching {
                GpuState.parse(
                    File(PATH, "gpu_available_frequencies").readText(),
                    File(PATH, "min_pwrlevel").readText(),
                    File(PATH, "max_pwrlevel").readText(),
                )
            }.getOrNull()
        }

        fun canBoost(context: Context): Boolean = runCatching {
            val power = context.getSystemService(PowerManager::class.java)!!
            val cool = power.currentThermalStatus == PowerManager.THERMAL_STATUS_NONE
            cool && !power.isPowerSaveMode
        }.getOrDefault(false)
    }
}
