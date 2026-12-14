// SPDX-License-Identifier: Apache-2.0
package com.grewal.notgamemode

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.os.FileObserver
import android.os.SystemClock
import android.widget.Toast
import com.grewal.notgamemode.DangerResult.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private const val GAME = "simulated.game"
private class Fixture {
    val ctx = Context()
    val guard = DangerGuard(ctx)
    val session = DangerSession()
    val alarm get() = ctx.alarms.next?.at

    init {
        check(ctx.noBackupFilesDir.parentFile.canonicalPath ==
            java.io.File(System.getProperty("java.io.tmpdir")).canonicalPath)
        ThermalProfile.current = ThermalProfile.GAME
        ThermalProfile.temp = "31000"
        ThermalProfile.unreadable = false
        ThermalProfile.beforeWrite = null
        SystemClock.now = 0L
        Toast.shown = 0
        FileObserver.watcher = null
    }

    fun confirm(now: Long = SystemClock.now) {
        SystemClock.now = now
        check(guard.sample()?.eligible() == true)
        check(tick(now) == IDLE && !session.armed())
        check(ctx.alarms.count == 0)
    }

    fun report() = checkNotNull(FileObserver.watcher).onEvent(FileObserver.MODIFY, null)

    fun start(now: Long = SystemClock.now) {
        confirm(now)
        report()
        check(tick(now) == STARTED)
        check(ThermalProfile.current == 6 && alarm == now + 8000L)
    }

    fun tick(at: Long): DangerResult {
        SystemClock.now = at
        val sample = guard.monitoredSample()
        val result = when {
            session.armed() -> session.update(guard, GAME, at, sample)
            sample?.canStart() == true -> session.start(guard, GAME, at, sample)
            else -> return IDLE
        }
        if (result != STARTED && result != ACTIVE) guard.stopMonitoring()
        return result
    }

    fun fire(intent: Intent = ctx.alarms.take()) {
        val receiver = DangerResetReceiver()
        receiver.onReceive(ctx, intent)
        receiver.awaitCompletion()
    }

    fun clean() {
        check(ThermalProfile.current == 0 && ctx.alarms.count == 0)
        check(ctx.noBackupFilesDir.listFiles().orEmpty().all { it.length() == 0L })
    }
}

private fun controls() {
    with(Fixture()) {
        start()
        ctx.power.isPowerSaveMode = true
        val saver = checkNotNull(guard.sample())
        check(saver.cool && saver.isPowerSave && !saver.eligible())
        check(tick(1000) == STOPPED && session.mayRecheck)
        clean()
        ctx.power.isPowerSaveMode = false
        start(2000)
        ctx.power.currentThermalStatus = 1
        val hot = checkNotNull(guard.sample())
        check(!hot.cool && !hot.isPowerSave && !hot.eligible())
        check(tick(3000) == STOPPED && session.mayRecheck)
        clean()
        println("CONTROL independent battery saver and Android thermal vetoes")
    }
    with(Fixture()) {
        start()
        ThermalProfile.temp = "51000"
        check(tick(1000) == STOPPED)
        clean()
        println("CONTROL fresh 51000 mC stops the session and cancels the alarm")
    }
    with(Fixture()) {
        start()
        ThermalProfile.current = ThermalProfile.CAMERA
        SystemClock.now = 8000
        fire()
        check(ThermalProfile.current == 15 && ctx.alarms.count == 0)
        println("CONTROL recovery leaves another profile owner untouched")
    }
}

private fun freshness() {
    with(Fixture()) {
        start()
        val stale = checkNotNull(FileObserver.watcher)
        for (i in 1L..34L) check(tick(i * 1000L) == ACTIVE)
        check(tick(35_000) == STOPPED)
        check(FileObserver.watcher == null)
        clean()
        confirm(36_000)
        stale.onEvent(FileObserver.MODIFY, null)
        check(tick(36_001) == IDLE && ThermalProfile.current == 0 && alarm == null)
        check(tick(48_000) == IDLE && !session.armed())
        clean()
        println("D1 stale sample and retired observer cannot authorize a restart")
    }
    with(Fixture()) {
        confirm()
        ThermalProfile.temp = "31001"
        check(tick(1000) == STARTED)
        session.cancel()
        check(tick(2000) == STOPPED)
        clean()
        println("D1 real change in the reading also confirms freshness")
    }
}

private fun lateWrite() = with(Fixture()) {
    confirm()
    report()
    ThermalProfile.beforeWrite = {
        check(alarm == 8000L)
        SystemClock.now = 8000L
        fire()
        check(alarm == 16000L && ThermalProfile.current == 19)
        SystemClock.now = 8100L
    }
    check(tick(0) == FAILED && !session.armed())
    clean()
    println("D2 slow write retains independent recovery and rolls back before reporting success")
}

private fun lateCallback() = with(Fixture()) {
    start()
    val original = checkNotNull(ctx.alarms.next).op.intent
    check(tick(4000) == ACTIVE && alarm == 12000L)
    check(ctx.alarms.next!!.op.intent.identifier != original.identifier)
    SystemClock.now = 8000L
    fire(original)
    check(ThermalProfile.current == 6 && alarm == 12000L)
    SystemClock.now = 12000L
    val old = ctx.alarms.take()
    check(tick(12100) == STOPPED)
    start(12300)
    check(alarm == 20300L && ctx.alarms.next!!.op.intent.identifier != old.identifier)
    SystemClock.now = 12500
    fire(old)
    check(ThermalProfile.current == 6 && alarm == 20300L)
    check(tick(13400) == ACTIVE)
    session.cancel()
    check(tick(13500) == STOPPED)
    clean()
    println("D3 callbacks for a previous deadline or session leave the new alarm intact")
}

private fun lockContention() = with(Fixture()) {
    confirm()
    report()
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val cancelled = CountDownLatch(1)
    ThermalProfile.beforeWrite = {
        entered.countDown()
        check(release.await(10, TimeUnit.SECONDS))
    }
    var start: DangerResult? = null
    val monitor = thread(name = "simulated-poll") { start = tick(0L) }
    check(entered.await(5, TimeUnit.SECONDS))
    val cancel = thread(name = "simulated-main") {
        check(session.armed())
        session.cancel()
        cancelled.countDown()
    }
    try {
        check(cancelled.await(5, TimeUnit.SECONDS))
        check(monitor.isAlive)
    } finally {
        release.countDown()
    }
    monitor.join(5000)
    cancel.join(5000)
    check(start == FAILED && !session.armed())
    clean()
    println("D4 cancellation returns during blocked I/O and the pending write rolls back")
}

private fun retryLimit() = with(Fixture()) {
    start()
    ThermalProfile.unreadable = true
    for (i in 1L..4L) {
        SystemClock.now = 8000L * i
        check(ctx.alarms.next!!.type == AlarmManager.ELAPSED_REALTIME_WAKEUP)
        fire()
    }
    check(Toast.shown == 1 && ThermalProfile.current == 6 && alarm == 92000L)
    check(ctx.alarms.next!!.type == AlarmManager.ELAPSED_REALTIME)
    SystemClock.now = 92000L
    fire()
    check(Toast.shown == 1 && alarm == 152000L)
    check(ctx.alarms.next!!.type == AlarmManager.ELAPSED_REALTIME)
    ThermalProfile.unreadable = false
    SystemClock.now = 152000L
    fire()
    clean()
    println("RECOVERY persistent read errors switch to non-waking retries and recover on the next successful read")
}

private fun alarmPermission() {
    with(Fixture()) {
        ctx.alarms.exact = false
        check(guard.sample() == null)
        check(!guard.scheduleReset(8_000L))
        check(ThermalProfile.current == ThermalProfile.GAME && ctx.alarms.count == 0)
        println("CONTROL no start without exact alarms")
    }
    // A permission check can succeed and scheduling can still throw before the call returns.
    for (race in listOf(false, true)) with(Fixture()) {
        start()
        ThermalProfile.unreadable = true
        ctx.alarms.exact = race
        ctx.alarms.throwOnSchedule = race
        SystemClock.now = 8000L
        fire()
        check(Toast.shown == 1 && ThermalProfile.current == 6 && alarm == 68000L)
        check(ctx.alarms.next!!.type == AlarmManager.ELAPSED_REALTIME)
        SystemClock.now = 68000L
        fire()
        check(Toast.shown == 1 && alarm == 128000L)
        check(ctx.alarms.next!!.type == AlarmManager.ELAPSED_REALTIME)
        ThermalProfile.unreadable = false
        SystemClock.now = 128000L
        fire()
        clean()
        println("RECOVERY exact alarm denial at " + (if (race) "schedule" else "check") +
            " falls back to a non-waking retry with a single warning")
    }
}

fun main() {
    controls()
    freshness()
    lateWrite()
    lateCallback()
    lockContention()
    retryLimit()
    alarmPermission()
}
