/*
 * SPDX-License-Identifier: Apache-2.0
 * Takt, 2026.
 */

package com.grewal.notgamemode

/** Store Hz, never an index that could mean a different clock after an OTA. */
data class GpuRange(val minHz: Int = 0, val maxHz: Int = 0) {
    val automatic get() = minHz == 0 && maxHz == 0
    fun valid(levels: List<Int>) = (minHz == 0 || minHz in levels) &&
        (maxHz == 0 || maxHz in levels) && (maxHz == 0 || minHz <= maxHz)

    /** The editor asks for confirmation when lowering a ceiling past a local floor.
     * Keep System and valid replacements available after an OTA or in Eco. */
    fun choices(levels: List<Int>, minimum: Boolean, saving: Boolean): List<Int> {
        if (minimum && saving) return listOf(0)
        return listOf(0) + levels.asReversed().filter { !minimum || maxHz == 0 || it <= maxHz }
    }

    fun conflictsWithMinimum(ceiling: Int) = ceiling != 0 && ceiling < minHz

    fun requests(levels: List<Int>): IntArray {
        require(valid(levels))
        // Peridot /vendor/etc/perf/commonresourceconfigs.xml, GPU major 0xA.
        // KGSL level zero is the highest clock. Omit unselected bounds altogether.
        val result = mutableListOf<Int>()
        if (minHz != 0) result.addAll(listOf(0x42804000, levels.indexOf(minHz)))
        if (maxHz != 0) result.addAll(listOf(0x42808000, levels.indexOf(maxHz)))
        return result.toIntArray()
    }
}

data class GpuState(val levels: List<Int>, val floor: Int, val ceiling: Int) {
    fun accepts(range: GpuRange): Boolean =
        (range.minHz == 0 || levels[floor] == range.minHz) &&
            (range.maxHz == 0 || levels[ceiling] == range.maxHz)

    companion object {
        fun parse(raw: String, low: String, high: String): GpuState? {
            val levels = raw.trim().split(Regex("\\s+")).map { it.toIntOrNull() ?: return null }
            // Preserve hardware indices. Never sort or filter a malformed table.
            if (levels.size !in 2..64 || levels.any { it !in 1_000_000..2_000_000_000 } ||
                !levels.zipWithNext().all { (a,b) -> a > b }) return null
            val floor = low.trim().toIntOrNull() ?: return null
            val ceiling = high.trim().toIntOrNull() ?: return null
            if (floor !in levels.indices || ceiling !in 0..floor) return null
            return GpuState(levels, floor, ceiling)
        }
    }
}

interface GpuDriver {
    fun read(): GpuState?
    fun acquire(ms: Int, values: IntArray): Boolean
    /** Throw when the broker did not confirm release. */
    fun release()
}

enum class GpuResult { SYSTEM, PENDING, CONFIRMED, UNAVAILABLE, REJECTED, CONFLICT, PAUSED }

/** One short Qualcomm request, owned by the poll thread. No direct KGSL writes. */
class GpuSession(private val driver: GpuDriver) {
    private var owner: String? = null
    private var range = GpuRange()
    private var selected = GpuRange()
    private var table = emptyList<Int>()
    private var first = 0L
    private var renewed = 0L
    private var held = false
    private var result = GpuResult.SYSTEM

    private var retryAt = 0L
    private var retryDelay = FIRST_RETRY_MS
    private var uncertainUntil = 0L

    // The Qualcomm client forgets its handle even on a negative release result. It
    // cannot be released twice. Allow a full lease from the failed acknowledgement.
    private fun stop(reason: GpuResult, now: Long?): GpuResult {
        if (held && runCatching { driver.release() }.isFailure) {
            uncertainUntil = (now ?: android.os.SystemClock.elapsedRealtime()) + LEASE_MS
        }
        held = false
        result = reason
        if (uncertainUntil != 0L) {
            if ((now ?: android.os.SystemClock.elapsedRealtime()) < uncertainUntil) return GpuResult.UNAVAILABLE
            uncertainUntil = 0L
        }
        return reason
    }

    fun clear(now: Long? = null): Boolean {
        owner = null
        selected = GpuRange()
        range = GpuRange()
        retryAt = 0L
        retryDelay = FIRST_RETRY_MS
        return stop(GpuResult.SYSTEM, now) == GpuResult.SYSTEM
    }

    /** Losing the preset table is not a switch to system defaults. Retain the
     * rejection / conflict latch until the owner or actual request changes. */
    fun unavailable(pkg: String, now: Long): GpuResult {
        if (pkg != owner) {
            clear(now)
            owner = pkg
        }
        if (result != GpuResult.REJECTED && result != GpuResult.CONFLICT && now >= retryAt) {
            stop(GpuResult.UNAVAILABLE, now)
            retryAt = now + retryDelay
            retryDelay = (retryDelay * 2).coerceAtMost(MAX_RETRY_MS)
        }
        return GpuResult.UNAVAILABLE
    }

    fun update(pkg: String?, desired: GpuRange, now: Long, allowFloor: Boolean,
               snapshot: GpuState? = null): GpuResult {
        if (now < uncertainUntil) return GpuResult.UNAVAILABLE
        if (pkg == null || desired.automatic) {
            return if (clear(now)) GpuResult.SYSTEM else GpuResult.UNAVAILABLE
        }
        val effective = if (allowFloor) desired else desired.copy(minHz = 0)
        if (effective.automatic) {
            return if (clear(now)) GpuResult.PAUSED else GpuResult.UNAVAILABLE
        }
        if (pkg != owner || range != effective || (!held && selected != desired)) {
            if (!clear(now)) return GpuResult.UNAVAILABLE
            range = effective
            owner = pkg
        } else if (!held && (result != GpuResult.UNAVAILABLE || now < retryAt)) {
            return result
        }
        selected = desired
        val state = snapshot ?: driver.read() ?: return unavailable(pkg, now)
        if (!desired.valid(state.levels) || (held && state.levels != table)) {
            return unavailable(pkg, now)
        }
        if (held && result == GpuResult.PENDING && now - first >= GRACE_MS &&
            !state.accepts(effective)) return stop(GpuResult.CONFLICT, now)
        if (held && now - renewed >= LEASE_MS) {
            if (!clear(now)) return GpuResult.UNAVAILABLE
            return update(pkg, desired, now, allowFloor, state)
        }
        if (held && now - first >= VERIFY_MS) {
            if (!state.accepts(effective)) {
                // An overlapping vendor hint can temporarily win. Never force the node.
                if (now - first >= GRACE_MS || result == GpuResult.CONFIRMED) {
                    return stop(GpuResult.CONFLICT, now)
                }
                return GpuResult.PENDING
            }
            result = GpuResult.CONFIRMED
            retryDelay = FIRST_RETRY_MS
            retryAt = 0L
        }
        if (!held || now - renewed >= RENEW_MS) {
            val acquired = runCatching { driver.acquire(LEASE_MS, effective.requests(state.levels)) }
                .getOrElse {
                    // No response to an acquisition can still mean the request took effect.
                    uncertainUntil = now + LEASE_MS
                    false
                }
            if (!acquired) return stop(GpuResult.REJECTED, now)
            if (!held) {
                result = GpuResult.PENDING
                first = now
                table = state.levels
            }
            held = true
            renewed = now
        }
        return result
    }

    companion object {
        private const val FIRST_RETRY_MS = 2000L
        private const val MAX_RETRY_MS = 30000L
        const val LEASE_MS = 6500
        const val RENEW_MS = 3500
        const val VERIFY_MS = 700
        const val GRACE_MS = 5500
    }
}
