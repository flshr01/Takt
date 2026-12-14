/*
 * SPDX-License-Identifier: Apache-2.0
 * Pure JVM checks. The clock, thermal node, alarms and preferences are all simulated.
 */
package com.grewal.notgamemode

import com.grewal.notgamemode.DangerResult.*

private const val GAME = "test.game"
private const val UI = "com.grewal.notgamemode"
private val cool = DangerSample(board = 32_000, level = 70, scale = 100, unplugged = true,
    healthy = true, cool = true)
private var checks = 0

private fun expect(description: String, passed: Boolean) {
    check(passed) { description }
    checks++
    println("ok $description")
}

private enum class Fault { NONE, REJECT, PARTIAL, IGNORED, UNREADABLE }

private class FakePort(var scenario: Int? = 19) : DangerPort {
    val session = DangerSession()
    val writes = mutableListOf<Int>()
    val deadlines = mutableListOf<Long>()
    var alarm: Long? = null
    var canSchedule = true
    var canReset = true
    var fault = Fault.NONE
    var afterWrite: (() -> Unit)? = null
    var afterAlarm: (() -> Unit)? = null
    var clock: Long? = null
    override fun elapsed(fallback: Long) = clock ?: fallback
    var reads = 0

    override fun read(): Int? {
        reads++
        return if (fault == Fault.UNREADABLE && scenario == 6) null else scenario
    }

    override fun scheduleReset(at: Long): Boolean {
        if (!canSchedule) return false
        deadlines += at
        alarm = at
        afterAlarm?.invoke()
        return true
    }

    override fun write(scenario: Int): Boolean {
        check(alarm != null) { "A recovery alarm must precede every write" }
        writes += scenario
        when (scenario) {
            6 -> {
                if (fault == Fault.REJECT) return false
                if (fault != Fault.IGNORED) this.scenario = 6
                afterWrite?.invoke()
                return fault != Fault.PARTIAL
            }
            0 -> {
                if (canReset) this.scenario = 0
                return canReset
            }
            else -> error("unexpected write $scenario")
        }
    }

    override fun cancelReset() {
        check(alarm != null && scenario != 6) { "Recovery cancelled before leaving No limits" }
        alarm = null
    }

    fun start(now: Long, sample: DangerSample? = cool, pkg: String = GAME) =
        session.start(this, pkg, now, sample)

    fun tick(now: Long, pkg: String? = GAME, sample: DangerSample? = cool) =
        session.update(this, pkg, now, sample)

    fun untouched() = writes.isEmpty() && deadlines.isEmpty() && reads == 0
    fun stopped() = !session.armed() && alarm == null && scenario == 0 && writes == listOf(6, 0)
}

private fun started(at: Long = 0, sample: DangerSample = cool) = FakePort().apply {
    check(start(at, sample) == STARTED)
}

private fun samples() {
    fun parsed(raw: String) = DangerSample.parseBoard("VIRTUAL-SENSOR0\n", raw)
    expect("Xiaomi board label and mC sysfs format", parsed(" 50999\n") == 50_999)
    expect("unknown or wrong sensor is not a board sample",
        listOf("", "invalid", "battery", "VIRTUAL-SENSOR1").all {
            DangerSample.parseBoard(it, "41234") == null
        })
    expect("refuse missing values, degrees, deci-degrees and bad units",
        listOf("", "no", "0", "51", "510", "-1", "50.5", "510000", "51100 x", "2147483648")
            .all { parsed(it) == null })
    expect("permit 50.999 C and reject readings from 51 C upwards",
        cool.copy(board = parsed("50999")).permits() &&
            !cool.copy(board = parsed("51000")).permits() &&
            !cool.copy(board = parsed("51001")).permits())
    expect("30 percent works with nonstandard scales and wide multiplication",
        cool.copy(level = 3, scale = 10).permits() &&
            cool.copy(level = Int.MAX_VALUE, scale = Int.MAX_VALUE).permits())
    expect("start at 48 C or lower and reject a warm start before scheduling an alarm",
        listOf(35_000, 43_000, 48_000, 48_001, 50_999).all {
            val reading = cool.copy(board = it)
            val pending = FakePort()
            if (it <= 48_000) reading.canStart() && pending.start(0, reading) == STARTED
            else !reading.canStart() && pending.start(0, reading) == FAILED && pending.untouched()
        })
    val rejected = mapOf(
        "missing data" to null,
        "missing board sensor" to cool.copy(board = null),
        "uninitialised board sensor" to cool.copy(board = 0),
        "board at 51 C" to cool.copy(board = 51_000),
        "board above 51 C" to cool.copy(board = 53_000),
        "plugged power" to cool.copy(unplugged = false),
        "unhealthy battery" to cool.copy(healthy = false),
        "Android thermal warning" to cool.copy(cool = false),
        "battery saver" to cool.copy(isPowerSave = true),
        "low charge" to cool.copy(level = 299, scale = 1000),
        "invalid level" to cool.copy(level = 101),
        "negative level" to cool.copy(level = -1),
        "zero scale" to cool.copy(level = 0, scale = 0),
        "negative scale" to cool.copy(scale = -1),
    )
    for ((reason, sample) in rejected) {
        val pending = FakePort()
        val active = started()
        expect("$reason blocks launch and consumes the request",
            pending.start(1, sample) == FAILED && pending.tick(2) == IDLE && pending.untouched())
        expect("$reason stops an active session without resuming",
            active.tick(1, sample = sample) == STOPPED && active.tick(2) == IDLE && active.stopped())
    }
    val gradual = started()
    expect("increasing temperature ends a session at 51 C",
        gradual.tick(1, sample = cool.copy(board = 43_500)) == ACTIVE &&
            gradual.tick(2, sample = cool.copy(board = 50_999)) == ACTIVE &&
            gradual.tick(3, sample = cool.copy(board = 51_000)) == STOPPED && gradual.stopped())
    expect("a fresh confirmation never overrides a hot board",
        gradual.start(4, cool.copy(board = 51_000)) == FAILED &&
            gradual.tick(5) == IDLE && gradual.stopped())
    expect("a confirmed relaunch is allowed as soon as the temperature permits",
        gradual.start(6) == STARTED)
}

private fun reports() {
    val feed = BoardReports()
    expect("cold reads never certify freshness", feed.current(45_000, 10L) == null)
    expect("frozen sensor is not revived on restart", BoardReports().current(45_000, 46_010L) == null)
    val stale = FakePort()
    val old = cool.copy(fresh = false)
    expect("an old sample never authorizes an immediate or a deferred start",
        stale.start(0, old) == FAILED && stale.tick(1) == IDLE &&
            stale.start(12_001, old) == FAILED && stale.untouched())
    expect("a new confirmation with fresh data can start and expired data revokes it",
        stale.start(12_003) == STARTED && stale.tick(12_004, sample = old) == STOPPED && stale.stopped())
    feed.published(10_000L)
    expect("identical value stays current after a new write",
        feed.current(45_000, 40_000L) == 45_000)
    expect("a frozen sensor cannot keep a session alive",
        feed.current(45_000, 45_000L) == null && feed.current(45_000, 46_000L) == null)
    expect("a new value confirms an update without an inotify callback",
        feed.current(45_001, 47_000L) == 45_001)
    expect("missing report never returns a cached temperature",
        feed.current(null, 48_000L) == null)
    val active = started()
    val constant = BoardReports().apply { published(0L) }
    for (sec in 1L..3_600L) {
        if (sec % 10L == 0L) constant.published(sec * 1_000L)
        val reading = constant.current(42_000, sec * 1_000L)
        check(active.tick(sec * 1_000L, sample = cool.copy(board = reading)) == ACTIVE)
    }
    expect("steady but freshly reported temperature keeps the game active for an hour",
        active.session.armed() && active.scenario == 6)
}

private fun preferences() {
    for (key in listOf("nolimits", "no_limits", "danger", "6")) {
        val ctx = android.content.Context()
        ctx.data.data["thermal_mode"] = key
        for (pkg in listOf(GAME, GamePrefs.DEVICE)) {
            ctx.data.data.putAll(mapOf("profile_$pkg" to key, "zen_$pkg" to key, "mode_$pkg" to key))
        }
        val prefs = GamePrefs(ctx)
        val profile = prefs.forApp(GAME)
        expect("stored $key cannot select scenario 6 or arm a new session",
            prefs.mode(GamePrefs.DEVICE) == "auto" && prefs.forApp(GamePrefs.DEVICE).thermal == "auto" &&
                prefs.mode(GAME) == "inherit" && profile.thermal == "auto" && profile.zen == "custom" &&
                prefs.active(GAME) == AppProfile() && ProfilePolicy.resolve(key) { 19 } == 19 &&
                FakePort().run { tick(0) == IDLE && !session.armed() && untouched() })
        expect("persistent $key setters reject writes atomically",
            runCatching { prefs.choose(GamePrefs.DEVICE, key) }.isFailure &&
                runCatching { prefs.choose(GAME, key) }.isFailure &&
                runCatching { prefs.update(GamePrefs.DEVICE, AppProfile(thermal = key)) }.isFailure &&
                runCatching { prefs.update(GamePrefs.DEVICE, AppProfile(zen = key)) }.isFailure &&
                runCatching { prefs.update(GAME, AppProfile(thermal = key)) }.isFailure &&
                runCatching { prefs.update(GAME, AppProfile(zen = key)) }.isFailure &&
                ctx.data.applies == 0)
    }
}

private fun profileCombinations() {
    val phone = GamePrefs.DEVICE
    for (device in GamePrefs.modes(phone)) for (app in GamePrefs.modes(GAME)) {
        val ctx = android.content.Context()
        val prefs = GamePrefs(ctx)
        prefs.update(phone, AppProfile(gpu = GpuRange(maxHz = 500_000_000)))
        prefs.update(GAME, AppProfile(thermal = "camera", touch = TouchOptions(enabled = true)))
        prefs.choose(phone, device)
        prefs.choose(GAME, app)
        val before = ctx.data.data.toMap()
        fun scenario(pkg: String): Int {
            val effective = prefs.active(pkg).resolve(emptyList(), false)
            return ProfilePolicy.resolve(effective.thermal) { ThermalProfile.NORMAL }
        }
        val base = scenario("launcher")
        val game = scenario(GAME)
        val port = FakePort(base)
        expect("one launch from phone $device and game $app preserves both profiles",
            port.start(1) == STARTED &&
                port.scenario == ThermalProfile.NO_LIMITS &&
                port.tick(2, "launcher") == STOPPED && port.stopped() &&
                scenario("launcher") == base && scenario(GAME) == game && ctx.data.data == before)
    }
}

private fun launchAndExit() {
    val d = FakePort()
    expect("idle and blank requests leave the port alone",
        d.tick(0) == IDLE && d.start(0, pkg = " ") == FAILED && d.untouched())
    expect("an invalid clock leaves the port alone",
        d.start(-1) == FAILED && d.tick(1) == IDLE && d.untouched())
    d.afterAlarm = { d.session.cancel() }
    expect("cancellation during alarm registration prevents the first thermal write",
        d.start(100) == FAILED && !d.session.armed() && d.alarm == null &&
            d.session.mayRecheck && d.writes.isEmpty())
    val delayed = FakePort().apply { clock = 8_001 }
    expect("a slow alarm registration cannot authorize a late write",
        delayed.start(0) == FAILED && delayed.alarm == null && delayed.writes.isEmpty())
    val activeGame = started()
    expect("a second request cannot replace a running lease",
        activeGame.start(1, pkg = "other") == FAILED &&
            activeGame.session.targetPackage() == GAME && activeGame.tick(2) == ACTIVE &&
            activeGame.deadlines.size == 1 && activeGame.writes == listOf(6))
    for (pkg in listOf(null, UI, "other")) {
        val active = started()
        expect("foreground changes to $pkg and consumes the session",
            active.tick(1, pkg) == STOPPED && active.tick(2) == IDLE && active.stopped())
    }
    val rolled = FakePort()
    expect("clock moving behind actual start stops the session",
        rolled.start(100) == STARTED && rolled.tick(99) == STOPPED && rolled.stopped())
    val transient = started()
    transient.session.cancel()
    expect("a clean power cancellation can be reconsidered after fresh checks",
        transient.tick(1) == STOPPED && transient.session.mayRecheck && transient.stopped() &&
            transient.start(2) == STARTED && !transient.session.mayRecheck)
    val replaced = started().apply { scenario = 1 }
    replaced.session.cancel()
    expect("a simultaneous power event cannot hide a lost lease",
        replaced.tick(1) == SUPERSEDED && !replaced.session.mayRecheck && replaced.scenario == 1)
    val expired = started()
    expired.session.cancel()
    expect("an expired lease must not retry after a simultaneous power event",
        expired.tick(8_000) == STOPPED && !expired.session.mayRecheck && expired.stopped())
    val manual = started()
    manual.session.cancel()
    expect("manual stop is idempotent and permits immediate confirmed relaunch",
        manual.tick(1) == STOPPED && manual.tick(2) == IDLE && manual.stopped() &&
            manual.start(2) == STARTED)
}

private fun deadlines() {
    val d = FakePort()
    val launch = 20_000L
    expect("verified write of 6 follows an eight second alarm from actual launch",
        d.start(launch) == STARTED && d.alarm == launch + 8_000 && d.reads >= 2 &&
            d.writes == listOf(6) && d.start(launch + 1) == FAILED)
    expect("renewal begins halfway through lease without another profile write",
        d.tick(launch + 3_999) == ACTIVE && d.deadlines.size == 1 &&
            d.tick(launch + 4_000) == ACTIVE && d.alarm == launch + 12_000 && d.writes == listOf(6))
    // Roll the recovery alarm for a day without requiring a relaunch.
    val day = 86_400_000L
    for (elapsed in 5_000L..day step 1_000L) {
        val time = launch + elapsed
        check(d.session.update(d, GAME, time, cool) == ACTIVE)
        check(d.alarm!! in (time + 1)..(time + DangerSession.LEASE_MS))
    }
    expect("24 hours of simulated play do not expire or rewrite the profile",
        d.writes == listOf(6) && d.session.armed() && d.alarm == launch + day + 8_000)
    expect("temperature cutoff is still active after 24 hours",
        d.tick(launch + day + 1, sample = cool.copy(board = 51_000)) == STOPPED && d.stopped())
    val missed = started()
    expect("missed lease expires at the boundary without a late renewal",
        missed.tick(8_000) == STOPPED && missed.deadlines.size == 1 && missed.stopped())
    val denied = FakePort().apply { canSchedule = false }
    expect("alarm unavailable prevents even a first write",
        denied.start(0) == FAILED &&
            denied.writes.isEmpty() && denied.tick(1) == IDLE)
    val lost = started().apply { canSchedule = false }
    expect("failed alarm renewal immediately restores normal",
        lost.tick(4_000) == STOPPED && !lost.session.mayRecheck && lost.deadlines.size == 1 && lost.stopped())
}

private fun ownershipAndRecovery() {
    expect("only known starting profiles are accepted", listOf(0, 1, 10, 11, 15, 19).all {
        FakePort(it).run { start(0) == STARTED && scenario == 6 }
    })
    expect("unknown, unreadable or pre-existing scenario 6 is never claimed",
        listOf(null, -1, 6, 99).all {
            FakePort(it).run { start(0) == FAILED &&
                deadlines.isEmpty() && writes.isEmpty() && !session.armed() }
        })
    expect("external reset or change is respected without another write",
        listOf(0, 1, 19, 99).all {
            started().run { scenario = it
                tick(1) == SUPERSEDED && scenario == it && writes == listOf(6) &&
                    alarm == null && tick(2) == IDLE }
        })
    val vanished = started().apply { scenario = null }
    expect("lost readback during a session triggers a normal reset",
        vanished.tick(1) == STOPPED && vanished.stopped())
    for (failure in listOf(Fault.REJECT, Fault.IGNORED, Fault.PARTIAL, Fault.UNREADABLE)) {
        val d = FakePort().apply { fault = failure }
        val result = d.start(0)
        val recovered = if (failure == Fault.REJECT || failure == Fault.IGNORED)
            d.scenario == 19 && d.writes == listOf(6) else d.stopped()
        expect("$failure write is never reported active and leaves no owned scenario",
            result == FAILED && recovered && d.alarm == null && d.tick(1) == IDLE)
    }
    val d = FakePort().apply { fault = Fault.PARTIAL; canReset = false }
    expect("partial write with failed rollback keeps the alarm and blocks new launches",
        d.start(0) == RESET_FAILED && d.alarm == 8_000L && d.session.armed() &&
            d.start(1) == FAILED && d.scenario == 6)
    expect("recovery retries only normal even when samples become unavailable",
        d.tick(1, null, null) == RESET_FAILED && d.writes == listOf(6, 0, 0) && d.alarm == 8_000L)
    d.canReset = true
    expect("successful retry cancels backstop and never re-arms",
        d.tick(2) == STOPPED && d.scenario == 0 && d.writes == listOf(6, 0, 0, 0) &&
            d.alarm == null && !d.session.armed() && d.tick(3) == IDLE)
    val lost = started().apply { canSchedule = false; canReset = false }
    expect("failed renewal and failed reset preserve the previous alarm",
        lost.tick(4_000) == RESET_FAILED && lost.alarm == 8_000L && lost.scenario == 6)
    lost.scenario = 0
    expect("independent alarm reset ends retries without reclaiming ownership",
        lost.tick(8_000) == SUPERSEDED && lost.stopped())
}

private fun independentRecovery() {
    val crashed = started()
    expect("independent receiver clears 6 without a live session",
        recoverDanger(crashed) && crashed.scenario == 0 && crashed.writes == listOf(6, 0))
    expect("stalled service respects recovery on its next poll",
        crashed.tick(8_001) == SUPERSEDED && crashed.stopped())
    expect("late reset does not overwrite other selected profiles",
        listOf(0, 1, 10, 11, 15, 19, 99).all {
            val other = FakePort(it)
            recoverDanger(other) && other.writes.isEmpty() && other.alarm == null
        })
    val missing = FakePort(null)
    expect("unknown scenario demands retry and avoids a blind write",
        !recoverDanger(missing) && missing.writes.isEmpty())
    val denied = started().apply { canReset = false }
    expect("failed recovery remains pending", !recoverDanger(denied) && denied.scenario == 6)
    denied.canReset = true
    expect("retry resets successfully", recoverDanger(denied) &&
        denied.scenario == 0 && denied.writes == listOf(6, 0, 0))
    val slow = FakePort().apply { afterWrite = { clock = 8_100L } }
    expect("D2 expired write rolls back before announcing a launch",
        slow.start(0) == FAILED && slow.stopped())

    val data = java.io.File("test.record")
    val worker = RecoveryRecord(data)
    val receiver = RecoveryRecord(data)
    val one = "first"
    val two = "second"
    expect("new alarm registered before a write", worker.replace(null, one) { true })
    expect("failed renewal preserves current recovery",
        !worker.replace(one, two) { false } && worker.owned(one) { true })
    expect("busy receiver must retry and cannot consume a pending write",
        worker.owned(one) { !receiver.finish(one) { error("must not reset while writing") } })
    expect("D3 stale callback cannot stop a new generation",
        worker.replace(one, two) { true } &&
        receiver.finish(one) { error("stale alarm") } && worker.owned(two) { true })
    expect("retry survives four failed recoveries",
        (1..4).all { !receiver.finish(two) { false } } && receiver.finish(two) { true } &&
            !worker.owned(two) { error("lease already expired") })

    val blocked = FakePort()
    val latch = java.util.concurrent.CountDownLatch(1)
    val release = java.util.concurrent.CountDownLatch(1)
    blocked.afterWrite = { latch.countDown(); release.await(3, java.util.concurrent.TimeUnit.SECONDS) }
    var result = IDLE
    val thread = kotlin.concurrent.thread { result = blocked.start(0) }
    check(latch.await(3, java.util.concurrent.TimeUnit.SECONDS))
    val canceller = kotlin.concurrent.thread { blocked.session.cancel() }
    canceller.join(1000)
    val cancelled = !canceller.isAlive
    release.countDown()
    thread.join(3000)
    expect("D4 stop does not wait for a blocked write and causes immediate rollback",
        cancelled && result == FAILED && blocked.stopped())
}

fun main() {
    independentRecovery()
    reports()
    samples()
    preferences()
    profileCombinations()
    launchAndExit()
    deadlines()
    ownershipAndRecovery()
    println("$checks Danger checks passed")
}
