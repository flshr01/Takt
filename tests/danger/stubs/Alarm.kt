// SPDX-License-Identifier: Apache-2.0
package android.app

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.grewal.notgamemode.DangerResetReceiver

/** Pending intents with a different identifier must not share their extras. */
class PendingIntent(private val manager: AlarmManager, var intent: Intent) {
    fun cancel() = manager.forget(this)

    companion object {
        const val FLAG_IMMUTABLE = 1
        const val FLAG_UPDATE_CURRENT = 2

        fun getBroadcast(ctx: Context, code: Int, intent: Intent, flags: Int): PendingIntent {
            check(code == 6 && intent.owner == DangerResetReceiver::class.java)
            check(flags and FLAG_IMMUTABLE != 0)
            val token = ctx.alarms.tokens.getOrPut(checkNotNull(intent.identifier)) {
                PendingIntent(ctx.alarms, intent)
            }
            if (flags and FLAG_UPDATE_CURRENT != 0) token.intent = intent
            return token
        }
    }
}

class AlarmManager {
    data class Alarm(val type: Int, val at: Long, val op: PendingIntent)
    val tokens = mutableMapOf<String, PendingIntent>()
    private val alarms = mutableMapOf<PendingIntent, Alarm>()
    val next get() = alarms.values.singleOrNull()
    val count get() = alarms.size
    var exact = true
    var throwOnSchedule = false

    fun canScheduleExactAlarms() = exact

    fun setExact(type: Int, at: Long, op: PendingIntent) {
        check(type == ELAPSED_REALTIME_WAKEUP)
        if (!exact || throwOnSchedule) throw SecurityException("simulated exact alarm denial")
        alarms[op] = Alarm(type, at, op)
    }
    fun set(type: Int, at: Long, op: PendingIntent) {
        check(type == ELAPSED_REALTIME)
        alarms[op] = Alarm(type, at, op)
    }
    fun take(): Intent {
        val alarm = checkNotNull(next)
        check(SystemClock.now >= alarm.at)
        alarms.remove(alarm.op)
        return alarm.op.intent
    }
    fun cancel(op: PendingIntent) {
        alarms.remove(op)
    }
    fun forget(op: PendingIntent) {
        cancel(op)
        tokens.values.remove(op)
    }

    companion object {
        const val ELAPSED_REALTIME_WAKEUP = 2
        const val ELAPSED_REALTIME = 3
    }
}
