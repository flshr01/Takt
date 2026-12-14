// SPDX-License-Identifier: Apache-2.0
package com.grewal.notgamemode

import android.app.ActivityManager.RunningTaskInfo as Task
import android.app.usage.UsageEvents.Event
import android.content.Intent
import android.os.Handler
import android.os.PowerManager
import android.os.SystemClock as Clock
import com.grewal.notgamemode.TouchFeatureManager as Touch

private const val GAME = "sample.game"
private const val READER = "sample.reader"
private const val PHONE = GamePrefs.DEVICE
private const val T = 500_000L
private val queue get() = Handler.queue
private val heat get() = ThermalProfile.active
private val danger get() = GameModeService.danger
private val report get() = SysfsTouchBackend.values[Touch.TOUCH_SUPER_REPORT] ?: 0

private fun tick(at: Long = Clock.time) {
    check(at >= Clock.time)
    var count = 0
    while (true) {
        val next = queue.minByOrNull { it.second }?.takeIf { it.second <= at } ?: break
        queue.remove(next)
        Clock.time = next.second
        next.first.run()
        check(++count <= 120) { "runaway worker" }
    }
    Clock.time = at
}

private fun fresh(privileged: Boolean = true): GameModeService {
    check(!danger.armed() && queue.isEmpty())
    ThermalProfile.active = 0
    ThermalProfile.rejected = 0
    ThermalProfile.requests.clear()
    ThermalProfile.invalidations = 0
    PerformanceController.clears = 0
    PerformanceController.failedClears = 0
    SysfsTouchBackend.values.clear()
    SysfsTouchBackend.failReportRestore = false
    DangerGuard.reading = DangerGuard.normal
    DangerGuard.alarmAllowed = true
    check(DangerGuard.deadline == null)
    Clock.time = T
    return GameModeService().apply {
        this.privileged = privileged
        val prefs = GamePrefs(this)
        prefs.choose(PHONE, "eco")
        prefs.update(GAME, AppProfile(zen = "performance", touch = TouchOptions(enabled = true)))
        prefs.choose(READER, "balanced")
        tasks.snapshot = listOf(Task(GAME))
        onCreate()
        check(receivers.size == 2 && pm.listener != null)
    }
}

private fun GameModeService.close() {
    onDestroy()
    tick()
    check(receivers.isEmpty() && pm.listener == null && data.listeners.isEmpty())
    check(queue.isEmpty() && !danger.armed() && DangerGuard.deadline == null)
    check(heat == 0 && report == 0 && PerformanceController.last.kernelMode == 0)
}

private fun GameModeService.sleep() {
    pm.isInteractive = false
    broadcast(Intent.ACTION_SCREEN_OFF)
    tick()
}

private fun lifecycle() {
    fresh().apply {
        tick()
        check(heat == 19 && report == 1 && PerformanceController.owner == GAME)
        tasks.snapshot = listOf(Task(READER))
        tick(T + 2000)
        check(heat == 0 && report == 0 && PerformanceController.owner == READER)
        tasks.snapshot = listOf(Task(GAME))
        tick(T + 4000)
        check(heat == 19 && report == 1 && events.reads == 0)
        sleep()
        check(heat == 0 && report == 0 && queue.isEmpty())
        pm.isInteractive = true
        lock.isKeyguardLocked = true
        broadcast(Intent.ACTION_SCREEN_ON)
        tick()
        check(queue.isEmpty() && heat == 0)
        lock.isKeyguardLocked = false
        fakeUsers.isUserUnlocked = false
        broadcast(Intent.ACTION_USER_PRESENT)
        tick()
        check(queue.isEmpty() && heat == 0)
        fakeUsers.isUserUnlocked = true
        broadcast(Intent.ACTION_USER_UNLOCKED)
        tick()
        check(heat == 19 && report == 1)
        for (action in listOf(Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_CHANGED,
                Intent.ACTION_PACKAGE_REMOVED)) broadcast(action, "package")
        check(ThermalProfile.invalidations == 3 && queue.size == 1)
        tasks.snapshot = listOf(Task(READER))
        tick()
        check(heat == 0)
        close()
    }
    fresh().apply {
        ThermalProfile.active = 6
        tick()
        check(ThermalProfile.requests == listOf(0, 19) && !danger.armed())
        close()
    }
    println("C1-C3: launch, switch, lock/unlock, package invalidation, orphaned scenario, shutdown")
}

private fun restore() {
    fresh().apply {
        tick()
        ThermalProfile.rejected = 1
        SysfsTouchBackend.failReportRestore = true
        PerformanceController.failedClears = 2
        sleep()
        check(heat == 19 && report == 1 && PerformanceController.clears == 1)
        check(queue.single().second == T + 1000)
        tick(T + 1000)
        check(heat == 0 && report == 0 && PerformanceController.clears == 2)
        check(queue.single().second == T + 3000)
        tick(T + 60_000)
        check(queue.isEmpty() && PerformanceController.clears == 3)
        check(ThermalProfile.requests == listOf(19, 0, 0))
        close()
    }
    fresh().apply {
        tick()
        ThermalProfile.rejected = 8
        sleep()
        for (delay in listOf(1, 2, 4, 8, 16, 32, 32, 32)) {
            check(queue.single().second == Clock.time + delay * 1000L)
            tick(queue.single().second)
        }
        check(heat == 0 && queue.isEmpty())
        close()
    }
    fresh().apply {
        tick()
        ThermalProfile.rejected = 1
        sleep()
        pm.isInteractive = true
        broadcast(Intent.ACTION_SCREEN_ON)
        tick(T + 1500)
        check(heat == 19 && report == 1 && queue.single().second == T + 2000)
        close()
    }
    println("F6: retry thermal, GPU and touch independently, cap retry delay, stop on recovery or wake")
}

private fun checkActive() {
    check(GameModeService.plusState == PlusStatus.ACTIVE)
    check(heat == 6 && danger.armed() && (DangerGuard.deadline ?: 0) > Clock.time)
    check(PerformanceController.last.kernelMode == 3)
}

private fun checkPaused() {
    check(heat == 0 && DangerGuard.deadline == null)
    check(PerformanceController.last.kernelMode == 2 && PerformanceController.last.gpu.automatic)
}

private fun activate(): GameModeService = fresh().apply {
    GamePrefs(this).confirmPlus(GAME)
    tick()
    checkActive()
    check(queue.single().second == T + 1000)
}

private fun screenOffEco() {
    fun idle(kernel: Int) {
        check(queue.isEmpty() && !danger.armed() && DangerGuard.deadline == null)
        check(heat == 0 && report == 0 && PerformanceController.owner.isEmpty())
        check(PerformanceController.last.gpu.automatic && PerformanceController.last.kernelMode == kernel)
    }

    fresh().apply {
        val prefs = GamePrefs(this)
        check(!prefs.screenOffEco && prefs.skipEcoOnPower)
        tick()
        sleep()
        idle(0)
        prefs.screenOffEco = true
        tick()
        idle(1)
        val saved = data.data.toMap()
        val clears = PerformanceController.clears
        tick(T + 8 * 60 * 60 * 1000L)
        check(PerformanceController.clears == clears && data.data == saved)
        prefs.screenOffEco = false
        tick()
        idle(0)
        close()
    }

    activate().apply {
        val prefs = GamePrefs(this)
        prefs.screenOffEco = true
        val saved = data.data.toMap()
        tick()
        checkActive()
        sleep()
        idle(1)
        check(GameModeService.plusState == null && prefs.plusConfirmed(GAME))
        pm.isInteractive = true
        lock.isKeyguardLocked = true
        broadcast(Intent.ACTION_SCREEN_ON)
        tick()
        idle(0)
        // The user opened another app from the lock screen. Do not revive stale Danger.
        tasks.snapshot = listOf(Task(READER))
        lock.isKeyguardLocked = false
        broadcast(Intent.ACTION_USER_PRESENT)
        tick()
        check(PerformanceController.owner == READER && PerformanceController.last.kernelMode == 2)
        check(heat == 0 && !danger.armed())
        sleep()
        idle(1)
        tasks.snapshot = listOf(Task(GAME))
        DangerGuard.reading = DangerGuard.normal.copy(fresh = false)
        pm.isInteractive = true
        broadcast(Intent.ACTION_SCREEN_ON)
        tick()
        checkPaused()
        DangerGuard.reading = DangerGuard.normal
        tick(Clock.time + 2000)
        checkActive()
        check(data.data == saved)
        close()
    }

    fresh().apply {
        val prefs = GamePrefs(this)
        prefs.screenOffEco = true
        fakeUsers.isUserUnlocked = false
        sleep()
        idle(0)
        fakeUsers.isUserUnlocked = true
        broadcast(Intent.ACTION_USER_UNLOCKED)
        tick()
        idle(1)
        for (source in listOf(1, 2, 4, 8)) {
            battery!!.plugged = source
            broadcast(Intent.ACTION_POWER_CONNECTED)
            tick()
            idle(0)
            battery!!.plugged = 0
            broadcast(Intent.ACTION_POWER_DISCONNECTED)
            tick()
            idle(1)
        }
        battery!!.plugged = 1
        broadcast(Intent.ACTION_POWER_CONNECTED)
        tick()
        idle(0)
        prefs.skipEcoOnPower = false
        tick()
        idle(1)
        val saved = data.data.toMap()
        close()
        // On a sticky restart, read the persisted settings without a new power broadcast.
        GameModeService().apply {
            data.data.putAll(saved)
            battery!!.plugged = 1
            pm.isInteractive = false
            onCreate()
            tick()
            idle(1)
            check(data.data == saved)
            close()
        }
    }

    fresh().apply {
        GamePrefs(this).screenOffEco = true
        tick()
        check(PerformanceController.last.kernelMode == 3 && report == 1)
        batteryDenied = true
        sleep()
        idle(0)
        batteryDenied = false
        battery = null
        sleep()
        idle(0)
        battery = Intent(Intent.ACTION_BATTERY_CHANGED) // snapshot has no EXTRA_PLUGGED
        sleep()
        idle(0)
        battery!!.plugged = 0
        PerformanceController.failedClears = 1
        broadcast(Intent.ACTION_POWER_DISCONNECTED)
        tick()
        check(queue.single().second == Clock.time + 1000)
        tick(Clock.time + 1000)
        idle(1)
        PerformanceController.failedClears = 1
        battery!!.plugged = 1
        broadcast(Intent.ACTION_POWER_CONNECTED)
        tick()
        check(queue.single().second == Clock.time + 1000)
        tick(Clock.time + 1000)
        idle(0)
        close()
    }
    println("Screen-off Eco: opt-in, 8h idle, direct boot, power, missing data, retry, lock, app change, restart")
}

private fun selection() {
    fresh().apply {
        val prefs = GamePrefs(this)
        prefs.choose(PHONE, "plus")
        prefs.choose(GAME, "plus")
        tick()
        check(heat == 19 && PerformanceController.owner == GAME)
        tasks.snapshot = listOf(Task("sample.other"))
        tick(T + 2000)
        check(heat == 19 && PerformanceController.owner == PHONE)
        check(6 !in ThermalProfile.requests && DangerGuard.deadline == null)
        prefs.confirmPlus(PHONE)
        tick(T + 4000)
        checkActive()
        check(PerformanceController.owner == PHONE)
        tasks.snapshot = listOf(Task(GAME))
        tick(T + 6000)
        // Existing app-specific Plus never borrows the phone's confirmation.
        check(heat == 19 && DangerGuard.deadline == null)
        prefs.confirmPlus(GAME)
        tick(T + 8000)
        checkActive()
        check(PerformanceController.owner == GAME)
        prefs.choose(PHONE, "eco")
        tick(T + 10000)
        checkActive()
        check(GameModeService.lastAppPlus == (GAME to PlusStatus.ACTIVE))
        prefs.choose(GAME, GamePrefs.INHERIT)
        check(GameModeService.lastAppPlus == null)
        tick(T + 12000)
        check(heat == 1 && PerformanceController.last.kernelMode == 1 && DangerGuard.deadline == null)
        close()
    }
    // Create a new service from the persisted selection, with no live session.
    val original = activate()
    val saved = original.data.data.toMap()
    original.close()
    check(saved == original.data.data)
    GameModeService().apply {
        data.data.putAll(saved)
        tasks.snapshot = listOf(Task(GAME))
        onCreate()
        tick()
        checkActive()
        check(saved == data.data)
        close()
    }
    println("Plus: explicit consent, phone fallback, app precedence and service restart")
}

private fun exits() {
    activate().apply {
        events.history.add(Event(GAME, Event.ACTIVITY_PAUSED, T + 849, 250))
        events.history.add(Event(READER, Event.ACTIVITY_RESUMED, T + 850, 250))
        tasks.snapshot = listOf(Task(READER))
        tick(T + 1000)
        check(!danger.armed() && heat == 0 && DangerGuard.deadline == null)
        tick(T + 61_000)
        check(heat == 0 && ThermalProfile.requests.count { it == 6 } == 1)
        tasks.snapshot = listOf(Task(GAME))
        tick(T + 63_000)
        checkActive()
        close()
    }
    activate().apply {
        GamePrefs(this).confirmPlus(PHONE)
        tasks.snapshot = emptyList()
        tick(T + 2000)
        check(heat != 6 && DangerGuard.deadline == null)
        tasks.snapshot = listOf(Task(GAME))
        tick(T + 4000)
        checkActive()
        close()
    }
    activate().apply {
        events.history.add(Event(READER, Event.ACTIVITY_RESUMED, T + 750, 500))
        events.history.add(Event(GAME, Event.ACTIVITY_RESUMED, T + 850, 500))
        tick(T + 1000)
        checkActive()
        tick(T + 2000)
        checkPaused()
        tick(T + 4000)
        checkActive()
        check(ThermalProfile.requests.count { it == 6 } == 2)
        close()
    }
    fresh(privileged = false).apply {
        events.history.add(Event(GAME, Event.ACTIVITY_RESUMED, T - 400))
        GamePrefs(this).confirmPlus(GAME)
        GamePrefs(this).confirmPlus(PHONE)
        tick(T + 13_000)
        check(events.reads > 0 && 6 !in ThermalProfile.requests && DangerGuard.deadline == null)
        close()
    }
    println("F2/F7: leave and return, unknown focus, no activation from usage history")
}

private fun temperature() {
    fresh().apply {
        GamePrefs(this).confirmPlus(GAME)
        val saved = data.data.toMap()
        fun board(temp: Int) {
            DangerGuard.reading = DangerGuard.normal.copy(board = temp)
            tick(Clock.time + 2000)
        }
        board(48_001)
        checkPaused()
        board(48_000)
        checkActive()
        board(50_999)
        checkActive()
        board(51_000)
        checkPaused()
        check(GameModeService.plusState == PlusStatus.COOLING)
        check(GameModeService.lastAppPlus == (GAME to PlusStatus.COOLING))
        board(48_001)
        checkPaused()
        board(48_000)
        checkActive()
        check(ThermalProfile.requests.count { it == 6 } == 2 && saved == data.data)
        close()
    }
    println("Plus: start and resume at 48 °C, release at 51 °C without changing preferences")
}

private fun revocation() {
    val good = DangerGuard.normal
    for ((action, blocked) in listOf(
        Intent.ACTION_POWER_CONNECTED to good.copy(unplugged = false),
        PowerManager.ACTION_POWER_SAVE_MODE_CHANGED to good.copy(isPowerSave = true)
    )) {
        activate().apply {
            DangerGuard.reading = blocked
            broadcast(action)
            tick()
            checkPaused()
            check(GameModeService.plusState == if (blocked.isPowerSave) PlusStatus.SAVER else PlusStatus.POWER)
            tick(T + 5000)
            checkPaused()
            DangerGuard.reading = good
            broadcast(if (action == Intent.ACTION_POWER_CONNECTED) Intent.ACTION_POWER_DISCONNECTED else action)
            tick(T + 7000)
            checkActive()
            close()
        }
    }
    activate().apply {
        DangerGuard.reading = good.copy(cool = false)
        pm.listener!!.notify(1)
        tick()
        checkPaused()
        check(GameModeService.plusState == PlusStatus.THERMAL)
        DangerGuard.reading = good
        pm.listener!!.notify(0)
        tick(T + 2000)
        checkActive()
        close()
    }
    activate().apply {
        sleep()
        check(!danger.armed() && heat == 0 && report == 0 && queue.isEmpty())
        check(DangerGuard.deadline == null && GamePrefs(this).mode(GAME) == "plus")
        DangerGuard.reading = good.copy(fresh = false)
        pm.isInteractive = true
        broadcast(Intent.ACTION_SCREEN_ON)
        tick(T + 13_000)
        checkPaused()
        check(GameModeService.plusState == PlusStatus.WAITING)
        check(ThermalProfile.requests.count { it == 6 } == 1)
        DangerGuard.reading = good
        tick(T + 15_000)
        checkActive()
        close()
    }
    for (bad in listOf(good.copy(board = null), good.copy(fresh = false),
            good.copy(level = 29), good.copy(healthy = false))) {
        activate().apply {
            DangerGuard.reading = bad
            tick(T + 1000)
            checkPaused()
            check(GameModeService.plusState == when {
                bad.board == null -> PlusStatus.UNAVAILABLE
                !bad.fresh -> PlusStatus.WAITING
                !bad.healthy -> PlusStatus.HEALTH
                else -> PlusStatus.LOW_BATTERY
            })
            tick(T + 5000)
            checkPaused()
            check(GamePrefs(this).mode(GAME) == "plus")
            DangerGuard.reading = good
            tick(T + 7000)
            checkActive()
            close()
        }
    }
    fresh().apply {
        DangerGuard.alarmAllowed = false
        GamePrefs(this).confirmPlus(GAME)
        tick(T + 2000)
        checkPaused()
        check(6 !in ThermalProfile.requests)
        DangerGuard.alarmAllowed = true
        tick(T + 4000)
        // A failed alarm prevents repeated writes until a different window is confirmed.
        checkPaused()
        tasks.snapshot = listOf(Task(READER))
        tick(T + 6000)
        tasks.snapshot = listOf(Task(GAME))
        tick(T + 8000)
        checkActive()
        DangerGuard.alarmAllowed = false
        tick(T + 16_000)
        checkPaused()
        check(ThermalProfile.requests.count { it == 6 } == 1)
        close()
    }
    activate().apply {
        DangerGuard.reading = good.copy(board = 51_000)
        ThermalProfile.rejected = 1
        tick(T + 1000)
        check(heat == 6 && DangerGuard.deadline != null)
        check(GameModeService.plusState == PlusStatus.RESET_FAILED)
        check(PerformanceController.last.kernelMode == 2 && PerformanceController.last.gpu.automatic)
        tick(T + 2000)
        checkPaused()
        check(ThermalProfile.requests == listOf(6, 0, 0))
        close()
    }
    println("Plus fallback: power, saver, thermal callback, lock, invalid readings and alarm failures")
}

private fun tilePause() {
    activate().apply {
        val saved = data.data.toMap()
        GameModeService.stopDanger(this)
        // The fake Context does not dispatch startService.
        onStartCommand(null, 0, 1)
        tick(T + 5000)
        checkPaused()
        check(GameModeService.plusState == PlusStatus.PAUSED)
        tasks.snapshot = emptyList()
        tick(T + 7000)
        tasks.snapshot = listOf(Task(GAME))
        tick(T + 9000)
        checkPaused()
        tasks.snapshot = listOf(Task(READER))
        tick(T + 11_000)
        check(heat == 0)
        tasks.snapshot = listOf(Task(GAME))
        tick(T + 13_000)
        checkActive()
        check(saved == data.data && ThermalProfile.requests.count { it == 6 } == 2)
        close()
    }
    println("QS: pause until a different app takes focus without erasing Plus")
}

private fun inheritance() {
    fresh().apply {
        val app = "sample.new"
        val prefs = GamePrefs(this)
        tasks.snapshot = listOf(Task(app))
        tick()
        check(heat == 1 && PerformanceController.last.gpu.maxHz == 500000000)
        prefs.choose(app, "custom")
        tick()
        check(heat == 1 && PerformanceController.last.gpu.maxHz == 500000000)
        val profile = prefs.forApp(app)
        prefs.update(app, profile.copy(inherited = profile.inherited and Field.TOUCH.bit.inv(),
            touch = TouchOptions(enabled = true, fast = true)))
        tick()
        check(heat == 1 && PerformanceController.last.gpu.maxHz == 500000000 && report == 1)
        prefs.choose(PHONE, "balanced")
        tick()
        check(heat == 0 && PerformanceController.last.gpu.automatic && report == 1)
        close()
    }
    println("A3: touch-only local override preserves phone thermal and GPU controls across mode changes")
}

private fun touchTest() {
    fresh().apply {
        tasks.snapshot = listOf(Task(packageName))
        // Reject a 240 Hz test while the saved phone profile requests 480 Hz.
        // Its settings must survive even if the user leaves the rejection open.
        GamePrefs(this).update(PHONE, AppProfile(touch = TouchOptions(true, true)))
        val saved = data.data.toMap()
        fun preview(enabled: Boolean, fast: Boolean): GameModeService.Companion.Preview {
            val req = GameModeService.test(this, TouchOptions(enabled, fast))!!
            check(req.confirmed == null)
            onStartCommand(null, 0, 1)
            tick()
            return req
        }
        check(preview(true,false).confirmed==true && report==0)
        check(preview(true,true).confirmed==true && report==1)
        SysfsTouchBackend.failReportRestore = true
        val rejected = preview(true,false)
        check(rejected.confirmed==false && report==1)
        tick(T + 4000)
        check(rejected.confirmed==false && report==1)
        check(preview(true,false).confirmed==true && report==0)
        check(preview(false,false).confirmed==true && SysfsTouchBackend.values[Touch.TOUCH_GAME_MODE]==0)
        val running = preview(true,true)
        tasks.snapshot = listOf(Task(READER))
        tick(T + 6000)
        check(running.confirmed==false && report==0)
        tasks.snapshot = listOf(Task(packageName))
        tick(T + 8000)
        check(running.confirmed==false && report==1)
        check(saved == data.data)
        GameModeService.test(this, null)
        close()
    }
    fresh().apply {
        tasks.snapshot = emptyList()
        val req = GameModeService.test(this, TouchOptions(true, true))!!
        tick()
        check(req.confirmed==null && report==0)
        tasks.snapshot = listOf(Task(packageName))
        tick(T + 2000)
        check(req.confirmed==true && report==1)
        SysfsTouchBackend.values[Touch.TOUCH_SUPER_REPORT] = 0
        tick(T + 8000)
        check(req.confirmed==false && report==0)
        check(SysfsTouchBackend.values[Touch.TOUCH_GAME_MODE]==0)
        GameModeService.test(this, null)
        close()
    }
    fresh(privileged=false).apply {
        events.history.add(Event(packageName, Event.ACTIVITY_RESUMED, T - 100))
        val req = GameModeService.test(this, TouchOptions(true, true))!!
        tick(T + 4000)
        check(events.reads > 0 && req.confirmed!=true && report==0)
        GameModeService.test(this, null)
        close()
    }
    println("A4: rejection stays inactive, explicit retry, baseline, delayed conflict, confirmed focus")
}

private fun tileCallbacks() {
    for (scenario in listOf("waiting", "cooling", "power", "pause", "override", "app")) {
        fresh().apply {
            val p = GamePrefs(this)
            if (scenario == "app") p.confirmPlus(GAME) else {
                p.confirmPlus(PHONE)
                if (scenario != "override") p.choose(GAME, GamePrefs.INHERIT)
            }
            val good = DangerGuard.normal
            DangerGuard.reading = when (scenario) {
                "waiting" -> good.copy(fresh = false)
                "cooling" -> good.copy(board = 51000)
                "power", "app" -> good.copy(unplugged = false)
                else -> good
            }
            tick()
            val saved = data.data.toMap()
            val tile = ThermalProfileTileService()
            tile.data = data
            tile.onStartListening()
            if (scenario == "pause") {
                checkActive()
                tile.onClick()
                onStartCommand(null, 0, 1)
                tick()
                checkPaused()
                check(tile.opened == 0)
            }
            tile.onClick()
            tick()
            check(tile.opened == 1 && data.data == saved) { scenario }
            tasks.snapshot = listOf(Task(packageName))
            tick(T + 2000)
            tile.onStopListening()
            close()
        }
    }
    fresh().apply {
        val tile = ThermalProfileTileService()
        tile.data = data
        tile.onStartListening()
        for (expected in listOf("balanced", "performance", "custom", "auto", "eco")) {
            tile.onClick()
            check(GamePrefs(this).mode(PHONE) == expected && tile.opened == 0)
        }
        tile.onStopListening()
        tick()
        close()
    }
    println("QS clicks: 6 protected cases preserve preferences, normal cycle skips Danger")
}

private fun guardedInheritance() {
    fresh().apply {
        val p = GamePrefs(this)
        p.confirmPlus(PHONE)
        val fields = Field.all and Field.TOUCH.bit.inv()
        p.update(GAME, p.forApp(GAME).copy(zen = "custom", inherited = fields))
        DangerGuard.reading = DangerGuard.normal.copy(board = 51000)
        tick()
        checkPaused()
        check(report == 1 && GameModeService.plusState == null)
        p.choose(GAME, GamePrefs.INHERIT)
        tick()
        checkPaused()
        DangerGuard.reading = DangerGuard.normal
        tick(T + 2000)
        checkActive()
        close()
    }
    fresh().apply {
        val prefs = GamePrefs(this)
        prefs.confirmPlus(GAME)
        events.denied = true
        tick(T + 8000)
        checkPaused()
        check(GameModeService.plusState == PlusStatus.FOCUS && 6 !in ThermalProfile.requests)
        events.denied = false
        tick(T + 10000)
        checkActive()
        events.unavailable = true
        tick(T + 20000)
        checkPaused()
        check(ThermalProfile.requests.count { it == 6 } == 1)
        events.unavailable = false
        tick(T + 22000)
        checkActive()
        val remove = Intent(Intent.ACTION_PACKAGE_REMOVED).apply {
            data = Intent.PackageUri(GAME)
            replacing = true
        }
        val receiver = receivers.filterValues { it.scheme == "package" }.keys.single()
        receiver.onReceive(this, remove)
        tick()
        checkActive()
        remove.replacing = false
        receiver.onReceive(this, remove)
        tick()
        check(!prefs.plusConfirmed(GAME) && !danger.armed() && heat != 6)
        close()
    }
    println("Scoped consent: manual touch, full inheritance, history loss, update and uninstall")
}

private fun respectExternalThermalChange() {
    activate().apply {
        ThermalProfile.active = 1
        tick(T + 1000)
        check(GameModeService.plusState == PlusStatus.PAUSED)
        check(DangerGuard.deadline == null && !danger.armed())
        check(heat == 1) { "External thermal mode 1 replaced by $heat, writes=${ThermalProfile.requests}" }
        tick(T + 4000)
        check(heat == 1 && ThermalProfile.requests == listOf(6))
        check(PerformanceController.last.kernelMode == 2 && PerformanceController.last.gpu.automatic)
        tasks.snapshot = emptyList()
        tick(T + 6000)
        tasks.snapshot = listOf(Task(GAME))
        tick(T + 8000)
        check(heat == 1 && !danger.armed())
        tasks.snapshot = listOf(Task(READER))
        tick(T + 10000)
        check(heat == 0)
        tasks.snapshot = listOf(Task(GAME))
        tick(T + 12000)
        checkActive()
        check(ThermalProfile.requests == listOf(6, 0, 6))
        close()
    }
    activate().apply {
        ThermalProfile.active = ThermalProfile.CAMERA
        sleep()
        check(heat == ThermalProfile.CAMERA && !danger.armed() && DangerGuard.deadline == null)
        pm.isInteractive = true
        broadcast(Intent.ACTION_SCREEN_ON)
        tick()
        check(heat == ThermalProfile.CAMERA && GameModeService.plusState == PlusStatus.PAUSED)
        GamePrefs(this).choose(GAME, "eco")
        tick()
        check(heat == ThermalProfile.ECO && GameModeService.plusState == null)
        GamePrefs(this).confirmPlus(GAME)
        tick()
        checkActive()
        close()
    }
    println("External thermal policy survives focus gaps and sleep until a new app or profile")
}

fun main() {
    respectExternalThermalChange()
    tileCallbacks()
    guardedInheritance()
    touchTest()
    lifecycle()
    restore()
    screenOffEco()
    selection()
    exits()
    temperature()
    revocation()
    tilePause()
    inheritance()
}
