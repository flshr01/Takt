// SPDX-License-Identifier: Apache-2.0
package com.grewal.notgamemode

import android.os.SystemClock
import android.content.Context
import com.grewal.notgamemode.TouchFeatureManager as Touch

object System { fun currentTimeMillis() = SystemClock.time }
object R { object string {
    const val danger_reset_failed = 6
    const val danger_stop = 7
    const val qs_thermal_tile_label = 8
    const val open_takt = 9
}}
class GameModeActivity
fun zenLabel(mode: String) = 100
class DangerGuard(c: Context) : DangerPort {
    companion object {
        val normal = DangerSample(32_000, 72, 100, true, true, true)
        var reading = normal
        var alarmAllowed = true
        var deadline: Long? = null
    }
    override fun read() = ThermalProfile.read()
    override fun write(scenario: Int) = ThermalProfile.apply(scenario)
    override fun scheduleReset(at: Long): Boolean {
        if (!alarmAllowed) return false
        deadline = at
        return true
    }
    override fun cancelReset() { deadline = null }
    fun monitoredSample() = reading
    fun stopMonitoring() {}
}

object ThermalProfile {
    const val NORMAL = 0; const val GAME = 19; const val VIDEO = 11; const val ECO = 1
    const val CAMERA = 15; const val NAVIGATION = 10; const val NO_LIMITS = 6
    var active = NORMAL
    var invalidations = 0
    var rejected = 0
    val requests = mutableListOf<Int>()
    fun read() = active
    fun apply(s: Int): Boolean {
        if (active == s) return true
        requests.add(s)
        if (rejected > 0) { rejected--; return false }
        active = s
        return true
    }
    fun forPackage(c: Context, pkg: String?) = NORMAL
    fun invalidatePackages() { invalidations++ }
}

class PerformanceController(c: Context) {
    companion object {
        var owner = ""
        var clears = 0
        var failedClears = 0
        var last = AppProfile()
    }
    fun clear(now: Long, screenOffEco: Boolean = false): Boolean {
        clears++
        if (failedClears > 0) { failedClears--; return false }
        last = AppProfile(kernelMode = if (screenOffEco) 1 else 0)
        owner = ""
        return true
    }
    fun update(saved: AppProfile, who: String): AppProfile {
        owner = who
        last = saved.resolve(listOf(950000000, 736000000, 500000000), true)
        return last
    }
}

fun createTouchSession(c: Context) = TouchSession()
object SysfsTouchBackend : TouchBackend {
    val values = mutableMapOf<Int, Int>()
    var failReportRestore = false
    override fun setModeValue(mode: Int, value: Int) {
        if (failReportRestore && mode == Touch.TOUCH_SUPER_REPORT && value == 0) {
            failReportRestore = false
            throw IllegalStateException("one rejected touch restore")
        }
        values[mode] = value
    }
    override fun isAvailable() = true
    override fun gameMode() = values[Touch.TOUCH_GAME_MODE] ?: 0
    override fun snapshot() = Touch.modes.associateWith { values[it] ?: 0 }
}
