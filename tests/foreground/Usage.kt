// SPDX-License-Identifier: Apache-2.0
package android.app.usage

class UsageEventsQuery(val from: Long, val end: Long, val types: IntArray) {
    class Builder(private val start: Long, private val end: Long) {
        private var types = intArrayOf()
        fun setEventTypes(vararg value: Int) = apply { types = value }
        fun build() = UsageEventsQuery(start, end, types)
    }
}

class UsageEvents(private val entries: List<Event>) {
    private var index = 0
    fun hasNextEvent() = index < entries.size
    fun getNextEvent(out: Event): Boolean {
        if (!hasNextEvent()) return false
        val next = entries[index++]
        out.packageName = next.packageName
        out.className = next.className
        out.eventType = next.eventType
        out.instanceId = next.instanceId
        return true
    }

    class Event(
        var packageName: String? = null, var eventType: Int = 0,
        val at: Long = 0, val delay: Long = 0,
        var className: String? = "Main", var instanceId: Int = 1
    ) {
        companion object {
            const val ACTIVITY_RESUMED = 1
            const val ACTIVITY_PAUSED = 2
            const val SCREEN_NON_INTERACTIVE = 16
            const val KEYGUARD_SHOWN = 17
            const val ACTIVITY_STOPPED = 23
            const val DEVICE_SHUTDOWN = 26
            const val DEVICE_STARTUP = 27
        }
    }
}

class UsageStatsManager {
    val history = mutableListOf<UsageEvents.Event>()
    var unavailable = false
    var denied = false
    var reads = 0
    fun queryEvents(query: UsageEventsQuery): UsageEvents? {
        reads++
        if (denied) throw SecurityException()
        if (unavailable) return null
        return UsageEvents(history.filter {
            it.at >= query.from && it.at < query.end && it.at + it.delay <= query.end &&
                it.eventType in query.types
        }.sortedBy { it.at })
    }
}
