/*
 * SPDX-License-Identifier: Apache-2.0
 * Takt, 2026.
 */

package com.grewal.notgamemode

import android.app.ActivityManager
import android.app.usage.UsageEvents
import android.app.usage.UsageEventsQuery
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.view.Display

/** Called on the profile worker. Never keep a previous package as proof of current focus. */
class ForegroundTracker(private val context: Context) {
    data class Focus(val pkg: String? = null, val confirmed: Boolean = false)

    private val tasks by lazy {
        runCatching {
            if (context.checkSelfPermission("android.permission.REAL_GET_TASKS") !=
                PackageManager.PERMISSION_GRANTED) null
            else Tasks(context)
        }.getOrNull()
    }
    private var resetAt = 0L

    fun reset() {
        resetAt = System.currentTimeMillis()
    }

    fun current(): Focus {
        val source = tasks
        if (source != null) {
            // Empty, inaccessible during a transition or ambiguous means unknown. Never
            // override a live task snapshot with older usage events.
            val pkg = runCatching { source.focusedPackage() }.getOrNull()
            return Focus(pkg, pkg != null)
        }
        // Only for builds without the system task API. History cannot certify focus.
        return Focus(runCatching { replay(System.currentTimeMillis()) }.getOrNull())
    }

    // A live task cannot prove that the event channel used for revocation also works.
    // Check it before arming to avoid repeated activation when events are inaccessible.
    fun historyAvailable(): Boolean = runCatching {
        val now = System.currentTimeMillis()
        now > 0 && transitions(now - 1, now) != null
    }.getOrDefault(false)

    /** A task can leave focus and return before the next poll. This check can
     * revoke a confirmed launch, never establish it. Repeat the last five seconds
     * so delayed transitions can still end the session after focus has returned. */
    fun switchedAway(pkg: String, sinceWall: Long): Boolean {
        val now = System.currentTimeMillis()
        if (pkg.isBlank() || sinceWall <= 0L || now < sinceWall) return true
        if (now - sinceWall <= 1L) return false
        val from = maxOf(sinceWall + 1L, now - 5_000L)
        return runCatching {
            val events = transitions(from, now) ?: return true
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                if (!events.getNextEvent(event)) return true
                when (event.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED -> if (event.packageName != pkg) return true
                    UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED ->
                        if (event.packageName == pkg) return true
                    else -> return true
                }
            }
            false
        }.getOrDefault(true)
    }

    private fun transitions(from: Long, now: Long): UsageEvents? {
        val query = UsageEventsQuery.Builder(from, now).setEventTypes(
            UsageEvents.Event.ACTIVITY_RESUMED, UsageEvents.Event.ACTIVITY_PAUSED,
            UsageEvents.Event.ACTIVITY_STOPPED, UsageEvents.Event.SCREEN_NON_INTERACTIVE,
            UsageEvents.Event.KEYGUARD_SHOWN, UsageEvents.Event.DEVICE_SHUTDOWN,
            UsageEvents.Event.DEVICE_STARTUP
        ).build()
        return context.getSystemService(UsageStatsManager::class.java)?.queryEvents(query)
    }

    private class Tasks(private val context: Context) {
        // The SDK used for local builds omits these platform fields.
        // If they are unavailable, fall back without assuming list order.
        private val info = ActivityManager.RunningTaskInfo::class.java
        private val focused = info.getField("isFocused")
        private val display = info.getField("displayId")
        private val user = info.getField("userId")
        private val localUser = Context::class.java.getMethod("getUserId").invoke(context) as Int

        @Suppress("DEPRECATION") // System app with REAL_GET_TASKS in the platform build.
        fun focusedPackage(): String? {
            // Retry a temporarily unavailable service on the next poll.
            val manager = context.getSystemService(ActivityManager::class.java) ?: return null
            // RunningTasks places focused tasks on every display ahead of other tasks.
            val task = manager.getRunningTasks(4).singleOrNull {
                display.getInt(it) == Display.DEFAULT_DISPLAY && focused.getBoolean(it)
            } ?: return null
            if (user.getInt(task) != localUser || !task.isRunning || !task.isVisible()) return null
            return task.topActivity?.packageName?.takeIf { it.isNotBlank() }
        }
    }

    private data class Window(val pkg: String, val name: String?, val instance: Int?)
    private val instanceId by lazy {
        runCatching { UsageEvents.Event::class.java.getMethod("getInstanceId") }.getOrNull()
    }

    private fun replay(now: Long): String? {
        if (now < resetAt) resetAt = now
        // Bounded, filtered replay on every fallback poll. Delayed events retain their
        // original timestamps, so advancing a cursor can permanently skip a switch.
        val from = maxOf(resetAt + 1L, now - 180_000L)
        if (from >= now) return null
        val events = transitions(from, now) ?: return null
        val resumed = mutableSetOf<Window>()
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            if (!events.getNextEvent(event)) return null
            when (event.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED,
                UsageEvents.Event.ACTIVITY_PAUSED,
                UsageEvents.Event.ACTIVITY_STOPPED -> {
                    val pkg = event.packageName?.takeIf { it.isNotBlank() } ?: return null
                    val window = Window(pkg, event.className, instanceId?.invoke(event) as? Int)
                    if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) resumed.add(window)
                    else resumed.remove(window)
                }
                else -> resumed.clear() // A screen lock or device restart invalidates all windows.
            }
        }
        // Multiple resumed packages do not establish which one has input focus.
        return resumed.map { it.pkg }.distinct().singleOrNull()
    }
}
