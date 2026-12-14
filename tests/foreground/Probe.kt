// SPDX-License-Identifier: Apache-2.0
package com.grewal.notgamemode

import android.app.ActivityManager.RunningTaskInfo as Task
import android.app.usage.UsageEvents.Event
import android.content.Context
import com.grewal.notgamemode.ForegroundTracker.Focus

private const val GAME = "sample.game"
private const val READER = "sample.reader"
private const val NOW = 500_000L

// Supply the worker's wall time directly without changing the exported tracker.
object System {
    var time = NOW
    fun currentTimeMillis() = time
}

private fun liveFocus() {
    val c = Context()
    val tracker = ForegroundTracker(c)
    c.usage.history.add(Event(GAME, Event.ACTIVITY_RESUMED, NOW - 60_001))
    fun expect(pkg: String?, vararg tasks: Task) {
        c.tasks.snapshot = tasks.toList()
        check(tracker.current() == Focus(pkg, pkg != null))
    }
    c.tasksAvailable = false
    expect(null, Task(GAME))
    c.tasksAvailable = true
    expect(GAME, Task(GAME))
    System.time += 3_600_000
    expect(GAME, Task(GAME))
    expect(READER, Task(GAME, isFocused = false), Task(READER))
    expect(GAME, Task(READER, displayId = 2), Task(GAME))
    expect(GAME, Task(GAME), Task(READER, isFocused = false))
    System.time = NOW
    expect(null, Task(READER, displayId = 2))
    expect(null, Task(GAME, userId = 10))
    expect(null, Task(GAME, isRunning = false))
    expect(null, Task(GAME, visible = false))
    expect(null, Task(GAME, isFocused = false))
    expect(null, Task(GAME), Task(READER))
    expect(null, Task(null))
    expect(null)
    c.tasks.denied = true
    expect(null, Task(GAME))
    c.tasks.denied = false
    expect(READER, Task(READER))
    check(c.usage.reads == 0)
    println("Live focus: cold start, long session, split screens, stale events, invalid and denied snapshots")
}

private fun replay() {
    val c = Context(privileged = false)
    val tracker = ForegroundTracker(c)
    val h = c.usage.history
    fun expect(pkg: String?) = check(tracker.current() == Focus(pkg, false))
    h.add(Event(GAME, Event.ACTIVITY_RESUMED, NOW - 60_001))
    expect(GAME)
    System.time += 90_000L
    expect(GAME)
    System.time += 30_000L
    expect(null)
    System.time = NOW
    c.usage.unavailable = true
    expect(null)
    c.usage.unavailable = false
    expect(GAME)
    h.add(Event(READER, Event.ACTIVITY_RESUMED, NOW - 4000))
    expect(null)
    h.add(Event(READER, Event.ACTIVITY_PAUSED, NOW - 3500))
    expect(GAME)
    h.add(Event(GAME, Event.ACTIVITY_RESUMED, NOW - 3000, className = "Other"))
    h.add(Event(GAME, Event.ACTIVITY_PAUSED, NOW - 2500))
    expect(GAME)
    h.add(Event(GAME, Event.ACTIVITY_RESUMED, NOW - 2300, className = "Other", instanceId = 2))
    h.add(Event(GAME, Event.ACTIVITY_STOPPED, NOW - 2000, className = "Other"))
    expect(GAME)
    h.add(Event(null, Event.SCREEN_NON_INTERACTIVE, NOW - 1200))
    expect(null)
    h.add(Event(READER, Event.ACTIVITY_RESUMED, NOW - 900))
    expect(READER)
    tracker.reset()
    h.add(Event(GAME, Event.ACTIVITY_RESUMED, NOW))
    expect(null)
    System.time += 2000
    expect(null)
    h.add(Event(GAME, Event.ACTIVITY_RESUMED, NOW + 500))
    expect(GAME)
    println("Fallback: bounded replay, null recovery, multi-resume, activity instances, lock and reset")
}

private fun latencySweep() {
    val delays = listOf(0L, 50L, 100L, 101L, 102L, 150L, 250L, 500L, 1250L, 2250L)
    for (delay in delays) {
        for (phase in 1L..1000L) {
            val c = Context(privileged = false)
            val tracker = ForegroundTracker(c)
            val h = c.usage.history
            h.add(Event(GAME, Event.ACTIVITY_RESUMED, NOW - 2100))
            h.add(Event(GAME, Event.ACTIVITY_PAUSED, NOW - phase, delay))
            h.add(Event(READER, Event.ACTIVITY_RESUMED, NOW - phase, delay))
            for (tick in listOf(NOW, NOW + 2000L, NOW + 4000L, NOW + 92_000L)) {
                System.time = tick
                val visible = NOW - phase + delay <= tick
                check(tracker.current() == Focus(if (visible) READER else GAME, false))
            }
        }
    }
    println("Fallback: 10000 delayed transitions, no stale game after publication, none confirmed")
}

private fun switchedAway() {
    val c = Context()
    val tracker = ForegroundTracker(c)
    val h = c.usage.history
    System.time = NOW
    c.tasks.snapshot = listOf(Task(GAME))
    h.add(Event(GAME, Event.ACTIVITY_PAUSED, NOW - 1))
    h.add(Event(READER, Event.ACTIVITY_RESUMED, NOW))
    check(!tracker.switchedAway(GAME, NOW))
    System.time += 1000
    h.add(Event(GAME, Event.ACTIVITY_RESUMED, NOW + 5))
    h.add(Event(READER, Event.ACTIVITY_STOPPED, NOW + 10))
    check(!tracker.switchedAway(GAME, NOW))
    h.add(Event(READER, Event.ACTIVITY_RESUMED, NOW + 700, 900))
    h.add(Event(GAME, Event.ACTIVITY_RESUMED, NOW + 800))
    check(!tracker.switchedAway(GAME, NOW))
    System.time += 1000
    check(tracker.current() == Focus(GAME, true))
    check(tracker.switchedAway(GAME, NOW))
    check(!tracker.switchedAway(GAME, NOW + 900))
    h.clear()
    for (type in listOf(Event.ACTIVITY_PAUSED, Event.ACTIVITY_STOPPED, Event.KEYGUARD_SHOWN,
            Event.SCREEN_NON_INTERACTIVE, Event.DEVICE_SHUTDOWN, Event.DEVICE_STARTUP)) {
        h.add(Event(GAME, type, NOW + 1800))
        check(tracker.switchedAway(GAME, NOW))
        h.clear()
    }
    System.time = NOW + 10_000
    h.add(Event(GAME, Event.ACTIVITY_PAUSED, NOW + 4999))
    check(!tracker.switchedAway(GAME, NOW))
    h.add(Event(GAME, Event.ACTIVITY_PAUSED, NOW + 5000))
    check(tracker.switchedAway(GAME, NOW))
    h.clear()
    check(tracker.switchedAway(GAME, NOW + 10_001))
    check(tracker.historyAvailable())
    c.usage.unavailable = true
    check(!tracker.historyAvailable() && tracker.switchedAway(GAME, NOW))
    c.usage.unavailable = false
    c.usage.denied = true
    check(!tracker.historyAvailable() && tracker.switchedAway(GAME, NOW))
    c.usage.denied = false
    check(tracker.historyAvailable())
    println("Revocation: same-ms boundary, delayed exit and return, stop, lock, restart, missing history")
}

fun main() {
    liveFocus()
    replay()
    latencySweep()
    switchedAway()
}
