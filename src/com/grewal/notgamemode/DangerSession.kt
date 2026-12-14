/*
 * SPDX-License-Identifier: Apache-2.0
 * Takt, 2026.
 */

package com.grewal.notgamemode

/** Xiaomi publishes a composite board temperature in millidegrees. Never substitute the
 * Android battery reading, which describes a different sensor in tenths of a degree. */
data class DangerSample(
    val board: Int?, val level: Int, val scale: Int, val unplugged: Boolean,
    val healthy: Boolean, val cool: Boolean, val fresh: Boolean = true,
    val isPowerSave: Boolean = false,
) {
    fun permits(): Boolean = fresh && eligible()
    fun canStart(): Boolean = permits() && board != null && board <= START_LIMIT
    fun validCharge() = scale > 0 && level in 0..scale
    fun enoughCharge() = validCharge() && 100L * level >= 30L * scale
    fun eligible(): Boolean = board != null && board in MIN_READING until LIMIT &&
        healthy && cool && !isPowerSave && unplugged && enoughCharge()

    companion object {
        const val LIMIT = 51_000
        // Leave a margin before a new session to avoid oscillating around the cutoff.
        const val START_LIMIT = 48_000
        // Reject empty, uninitialised and wrong-unit readings (e.g. 51 or 510).
        private const val MIN_READING = 1_000
        fun parseBoard(sensor: String, raw: String): Int? {
            if (sensor.trim() != "VIRTUAL-SENSOR0") return null
            return raw.trim().toIntOrNull()?.takeIf { it in MIN_READING..150_000 }
        }
    }
}

/** mi_thermald normally publishes every ten seconds. Detect a stalled source even when
 * sysfs still contains a parseable value. Identical readings are valid on fresh writes. */
class BoardReports {
    private var lastValue: Int? = null
    private var lastReport = -1L

    @Synchronized fun published(now: Long) {
        lastReport = maxOf(now, lastReport)
    }

    @Synchronized fun current(value: Int?, now: Long): Int? {
        if (value == null) return null
        // The first read establishes a baseline, not the age of that sample.
        if (lastValue != null && value != lastValue) published(now)
        lastValue = value
        return value.takeIf { lastReport >= 0 && now - lastReport in 0 until 35_000L }
    }
}

interface DangerPort {
    fun elapsed(fallback: Long): Long = fallback
    fun read(): Int?
    fun write(scenario: Int): Boolean
    fun scheduleReset(at: Long): Boolean
    fun cancelReset()
}

/** Only the evaluation scenario belongs to the alarm. Never overwrite another owner. */
fun recoverDanger(port: DangerPort): Boolean {
    val scenario = port.read() ?: return false
    return scenario != ThermalProfile.NO_LIMITS || port.write(ThermalProfile.NORMAL)
}

enum class DangerResult { IDLE, STARTED, ACTIVE, STOPPED, SUPERSEDED, FAILED, RESET_FAILED }

/** One verified foreground window per lease. A saved choice never restores a live lease.
 * The service owns all transitions. UI and system callbacks can revoke, never extend a session. */
class DangerSession {
    @Volatile private var target: String? = null
    private var started = -1L
    private var expiry = 0L
    @Volatile private var cancelled = false
    // A power or thermal callback can race a new, already healthy battery reading.
    // Only an orderly revocation may be reconsidered without a new foreground window.
    var mayRecheck = false
        private set

    fun armed() = target != null
    fun targetPackage() = target
    fun cancel() { if (target != null) cancelled = true }

    private fun finish(port: DangerPort, error: Boolean = false, recheck: Boolean = false): DangerResult {
        mayRecheck = false
        val running = started >= 0L
        var superseded = false
        if (running) {
            cancelled = true
            // Keep the backstop armed if we cannot verify recovery. Never keep requesting 6.
            val current = port.read()
            if ((current == null || current == ThermalProfile.NO_LIMITS) &&
                !port.write(ThermalProfile.NORMAL)) return DangerResult.RESET_FAILED
            superseded = current != null && current != ThermalProfile.NO_LIMITS
            mayRecheck = recheck && current == ThermalProfile.NO_LIMITS
        } else mayRecheck = recheck
        if (expiry > 0) port.cancelReset()
        target = null
        started = -1L
        expiry = 0L
        return when {
            error -> DangerResult.FAILED
            superseded -> DangerResult.SUPERSEDED
            running -> DangerResult.STOPPED
            else -> DangerResult.IDLE
        }
    }

    /** The caller has confirmed current focus and consent. Never queue a deferred launch. */
    @Synchronized fun start(port: DangerPort, pkg: String, now: Long,
                            sample: DangerSample?): DangerResult {
        if (armed()) return DangerResult.FAILED
        mayRecheck = false
        if (pkg.isBlank() || now < 0 || sample?.canStart() != true) return DangerResult.FAILED
        cancelled = false
        target = pkg
        val current = port.read()
        if (current !in listOf(ThermalProfile.NORMAL, ThermalProfile.ECO, ThermalProfile.GAME,
                ThermalProfile.NAVIGATION, ThermalProfile.CAMERA, ThermalProfile.VIDEO) ||
            !port.scheduleReset(now + LEASE_MS)) return finish(port, error = true)
        expiry = now + LEASE_MS
        if (port.elapsed(now) !in now until expiry) return finish(port, error = true)
        if (cancelled) return finish(port, error = true, recheck = true)
        // A failed readback can still mean a successful write. Roll back even in this case.
        started = now
        if (!port.write(ThermalProfile.NO_LIMITS) || port.read() != ThermalProfile.NO_LIMITS) {
            return finish(port, error = true)
        }
        if (port.elapsed(now) !in now until expiry) return finish(port, error = true)
        if (cancelled) return finish(port, error = true, recheck = true)
        return DangerResult.STARTED
    }

    @Synchronized fun update(port: DangerPort, pkg: String?, now: Long,
                             sample: DangerSample?): DangerResult {
        val expected = target ?: return DangerResult.IDLE
        if (now !in started until expiry) return finish(port)
        if (cancelled || sample?.permits() != true) return finish(port, recheck = true)
        if (pkg != expected || port.read() != ThermalProfile.NO_LIMITS) return finish(port)
        // Only a missed health check expires the lease. Never reassert a superseded scenario.
        if (expiry - now <= LEASE_MS / 2) {
            val next = now + LEASE_MS
            if (!port.scheduleReset(next) || port.elapsed(now) >= expiry) return finish(port)
            expiry = next
        }
        if (port.elapsed(now) >= expiry) return finish(port)
        if (cancelled) return finish(port, recheck = true)
        return DangerResult.ACTIVE
    }

    companion object {
        const val LEASE_MS = 8_000L
    }
}
