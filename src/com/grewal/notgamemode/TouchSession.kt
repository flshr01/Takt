/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for Takt, 2026.
 */

package com.grewal.notgamemode

import com.grewal.notgamemode.TouchFeatureManager as Touch

/** Persist only panel state. A restart must never resume a test or a profile by itself. */
data class TouchLease(
    val before: Map<Int, Int>,
    val requested: Map<Int, Int>,
    // A rejected transition may leave the previous request in the panel.
    val previous: Map<Int, Int> = emptyMap(),
) {
    fun owns(mode: Int, value: Int) = requested[mode] == value || previous[mode] == value
}

interface TouchJournal {
    fun load(): TouchLease?
    fun store(lease: TouchLease?): Boolean
}

/** One writer owns the panel until the last tuned app leaves the foreground. */
class TouchSession(
    private val backend: TouchBackend = SysfsTouchBackend,
    private val recovery: TouchJournal? = null,
) {
    private var lease = recovery?.load()
    private var recovering = lease != null
    private var previous: TouchOptions? = null
    private var rotation = -1
    private var verified = emptyMap<Int, Int>()
    private var resetSeen = false
    private var yielded = false
    private var skipped = 0
    private var interval = 1

    fun update(options: TouchOptions?, displayRotation: Int, probeRate: Boolean = false): Boolean {
        val angle = displayRotation.takeIf { it in 0..3 } ?: rotation
        if (probeRate || previous != options || rotation != angle) {
            skipped = 0
            interval = 1
            if (previous != options) yielded = false
            previous = options
            rotation = angle
        }
        if (skipped > 0) {
            skipped--
            return false
        }
        val ok = when {
            options?.enabled != true || yielded -> restore()
            recovering && !restore() -> false
            else -> apply(options, angle, probeRate)
        }
        if (ok) {
            interval = 1
            // Catch a panel reset without reading sysfs on every service tick.
            skipped = if (options?.enabled == true) VERIFY_POLLS - 1 else 0
        } else {
            // Retry once on the next tick, then wait 2, 4, 8 and 16 polls.
            skipped = interval - 1
            interval = minOf(16, interval * 2)
        }
        return ok && (!probeRate || REPORT in verified)
    }

    /** An explicit tap gets one attempt. Subsequent polls only verify the result, so
     * a rejected request or an external change cannot silently turn into a new test. */
    fun preview(options: TouchOptions, displayRotation: Int, expectRate: Boolean,
                first: Boolean): Boolean {
        if (first) {
            // An explicit retry is allowed even after yielding to another writer.
            yielded = false
            skipped = 0
            interval = 1
        } else {
            if (!confirmsTest(options, expectRate)) return false
            if (!options.enabled || displayRotation == rotation) return true
        }
        return update(options, displayRotation, probeRate = first && expectRate && options.enabled) &&
            confirmsTest(options, expectRate)
    }

    /** Called on the service thread. Never infer success from the requested mode. */
    fun confirmsTest(options: TouchOptions, expectRate: Boolean = true): Boolean {
        // A system baseline may have game mode enabled by another owner. Check
        // that it can be read independently, without forcing either flag off.
        if (!options.enabled) return lease == null && read() != null
        if (yielded || recovering || verified[GAME] != 1) return false
        val actual = read() ?: return false
        if (verified.any { (mode, value) -> actual[mode] != value }) return false
        return when (actual[REPORT]) {
            null -> !expectRate && !options.fast
            1 -> options.fast
            else -> !options.fast
        }
    }

    private fun read(): Map<Int, Int>? {
        if (!backend.isAvailable()) return null
        return backend.snapshot()
            .filter { (mode, value) -> Touch.valid(mode, value) }
            .takeIf { GAME in it }
    }

    private fun remember(next: TouchLease?): Boolean {
        if (next != lease && recovery?.store(next) == false) return false
        lease = next
        return true
    }

    private fun apply(options: TouchOptions, angle: Int, probeRate: Boolean): Boolean {
        val current = read() ?: return false
        val before = lease?.before ?: current
        if (verified.keys.any { it !in current }) return false
        if (verified.any { (mode, value) -> current[mode] != value }) {
            // Reapply after a full reset once. Do not fight another settings writer.
            if (resetSeen || verified.keys.any { current[it] != before[it] }) {
                yielded = true
                return restore()
            }
            resetSeen = true
            verified = emptyMap()
        }
        val expert = options.preset in 1..3 && PRESET in before
        val goal = buildMap {
            put(GAME, 1)
            put(PRESET, if (expert) options.preset else 0)
            Touch.TUNING_RANGES.forEach { (mode, range) ->
                // A write to filters 0..3 clears the hardware preset.
                if (!expert || mode == Touch.TOUCH_EDGE_FILTER) {
                    put(mode, (options.values[mode] ?: range.def).coerceIn(range.min, range.max))
                }
            }
            put(REPORT, if (options.fast) 1 else 0)
            if (angle in 0..3) put(ANGLE, angle)
        }.filterKeys { it in before }
        if ((probeRate && REPORT !in goal) || goal.keys.any { it !in current }) return false

        if (probeRate || goal.any { (mode, value) -> current[mode] != value }) {
            val last = lease
            val requests = last?.requested.orEmpty() + goal
            val prior = current.filter { (mode, value) ->
                value != before[mode] && value != requests[mode] && last?.owns(mode, value) == true
            }
            if (!remember(TouchLease(before, requests, prior))) return false
            verified = emptyMap()
            // Do not raise the report rate or tune filters without confirmed game mode.
            if (current[GAME] != 1 && (!write(GAME, 1) || backend.gameMode() != 1)) {
                return false
            }
            for ((mode, value) in goal) {
                if (probeRate && mode == REPORT) continue
                if (mode != GAME && current[mode] != value) write(mode, value)
            }
            // The initial 0 can be a cached default. Send one explicit request
            // after the filters, even for 240 Hz, only in a new test.
            if (probeRate && !write(REPORT, goal.getValue(REPORT))) return false
            val actual = read() ?: return false
            if (goal.any { (mode, value) -> actual[mode] != value }) return false
        }
        val committed = lease
        if (committed != null && committed.previous.isNotEmpty()) {
            // A hardware preset may have hidden a previous manual filter whose
            // replacement failed. Keep that filter's last applied value for rollback.
            val retained = committed.requested + committed.previous + goal
            if (!remember(TouchLease(before, retained))) return false
        }
        verified = goal
        return true
    }

    /** Return false until every outstanding value was either restored or taken over. */
    fun restore(): Boolean {
        verified = emptyMap()
        resetSeen = false
        skipped = 0
        val saved = lease ?: return true
        recovering = true
        val current = read() ?: return false
        // A third value belongs to someone else. Missing nodes may return on resume.
        val pending = saved.before.filter { (mode, initial) ->
            val value = current[mode]
            mode in saved.requested && (value == null || value == initial || saved.owns(mode, value))
        }
        // Individual filters clear the preset. Leave another writer's preset alone.
        val protected = PRESET in saved.before && PRESET !in pending
        val targets = if (protected) pending.filterKeys { !isManualFilter(it) } else pending
        val changes = targets.filter { (mode, value) -> mode in current && current[mode] != value }
        if (changes.isNotEmpty()) {
            val filters = changes.keys.any(::isManualFilter)
            val preset = current[PRESET]
            if (filters && PRESET in pending) {
                if (preset == null) return false
                // A restart between filter restoration and reselecting the original
                // preset can see the automatic, intermediate value 0.
                if (preset != 0 && pending[PRESET] != 0 && !remember(saved.copy(
                        requested = saved.requested + (PRESET to preset),
                        previous = saved.previous + (PRESET to 0),
                    ))) return false
            }
            for ((mode, value) in changes) {
                if (mode != PRESET && mode != GAME) write(mode, value)
            }
            if (PRESET in changes || (filters && PRESET in pending && pending[PRESET] != 0)) {
                write(PRESET, pending.getValue(PRESET))
            }
            changes[GAME]?.let { write(GAME, it) }
        }
        val actual = if (changes.isEmpty()) current else read() ?: return false
        if (targets.any { (mode, value) -> actual[mode] != value }) return false
        if (!remember(null)) return false
        recovering = false
        return true
    }

    private fun isManualFilter(mode: Int) =
        mode in Touch.TUNING_RANGES && mode != Touch.TOUCH_EDGE_FILTER

    private fun write(mode: Int, value: Int): Boolean = try {
        backend.setModeValue(mode, value)
        true
    } catch (_: IllegalStateException) {
        false
    }

    companion object {
        private const val GAME = Touch.TOUCH_GAME_MODE
        private const val PRESET = Touch.TOUCH_EXPERT_MODE
        private const val REPORT = Touch.TOUCH_SUPER_REPORT
        private const val ANGLE = Touch.TOUCH_PANEL_ORIENTATION
        private const val VERIFY_POLLS = 10
    }
}
