/*
 * SPDX-License-Identifier: Apache-2.0
 * Takt, 2026.
 */

package com.grewal.notgamemode

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.FileObserver
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import java.io.File

private const val RETRY = "danger_recovery_attempt"

/** Each alarm gets a distinct identity. The two processes serialize only the short
 * ownership check and write, never a UI callback or a wait for a sensor. */
class DangerGuard(private val context: Context) : DangerPort {
    private val alarms by lazy { context.getSystemService(AlarmManager::class.java)!! }
    private val recovery by lazy {
        RecoveryRecord(File(context.createDeviceProtectedStorageContext().noBackupFilesDir, "thermal-recovery"))
    }
    private var ticket: String? = null
    private var deadline = 0L

    private fun reset(id: String, attempt: Int = 0): PendingIntent {
        val intent = Intent(context, DangerResetReceiver::class.java)
            .setIdentifier(id)
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            .putExtra(RETRY, attempt)
        return PendingIntent.getBroadcast(context, 6, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    override fun elapsed(fallback: Long) = SystemClock.elapsedRealtime()
    override fun read() = ThermalProfile.read()
    override fun write(scenario: Int): Boolean {
        if (scenario != ThermalProfile.NO_LIMITS) return ThermalProfile.apply(scenario)
        val id = ticket ?: return false
        return recovery.owned(id) {
            SystemClock.elapsedRealtime() < deadline && ThermalProfile.apply(scenario)
        }
    }

    override fun scheduleReset(at: Long): Boolean {
        val next = java.util.UUID.randomUUID().toString()
        val previous = ticket
        val ok = recovery.replace(previous, next) {
            if (!alarms.canScheduleExactAlarms() || at <= SystemClock.elapsedRealtime()) false
            else {
                alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, reset(next))
                true
            }
        }
        if (!ok) return false
        ticket = next
        deadline = at
        previous?.let { cancel(it) }
        return true
    }

    private fun cancel(id: String) {
        runCatching {
            val pi = reset(id)
            alarms.cancel(pi)
            pi.cancel()
        }
    }

    override fun cancelReset() {
        ticket?.let { id ->
            recovery.finish(id) { true }
            cancel(id)
        }
        ticket = null
    }

    fun recover(id: String?, attempt: Int): Boolean {
        if (recovery.finish(id) { recoverDanger(this) }) return true
        // A slow first write may still be in progress. Retry independently, including
        // after a process crash. After the short retries, do not wake a sleeping device.
        return runCatching {
            val now = SystemClock.elapsedRealtime()
            if (attempt < 3 && runCatching {
                    check(alarms.canScheduleExactAlarms())
                    alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        now + DangerSession.LEASE_MS, reset(id.orEmpty(), attempt + 1))
                }.isSuccess) return true
            // Exact-alarm permission can disappear between activation and rollback.
            alarms.set(AlarmManager.ELAPSED_REALTIME, now + 60_000L, reset(id.orEmpty(), 4))
            attempt >= 4
        }.getOrDefault(false)
    }

    private var observer: FileObserver? = null
    private var reports: BoardReports? = null

    // Only watch while a confirmed Plus profile is in focus. Changes still count on kernels where
    // sysfs modify events are unavailable.
    fun monitoredSample(): DangerSample? {
        val feed = reports ?: BoardReports().also { newFeed ->
            reports = newFeed
            observer = object : FileObserver(value, FileObserver.MODIFY) {
                override fun onEvent(event: Int, path: String?) {
                    if (event and FileObserver.MODIFY != 0) {
                        newFeed.published(SystemClock.elapsedRealtime())
                    }
                }
            }.also { it.startWatching() }
        }
        val reading = sample() ?: return null
        return reading.copy(fresh = feed.current(reading.board, SystemClock.elapsedRealtime()) != null)
    }

    fun stopMonitoring() {
        observer?.stopWatching()
        observer = null
        reports = null
    }

    fun sample(): DangerSample? = runCatching {
        if (Build.DEVICE != "peridot" || !ThermalProfile.isAvailable() ||
            !alarms.canScheduleExactAlarms()) return null
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return null
        fun extra(name: String) = intent.getIntExtra(name, -1)
        val pm = context.getSystemService(PowerManager::class.java)!!
        DangerSample(
            board = boardTemperature(),
            level = extra(BatteryManager.EXTRA_LEVEL),
            scale = extra(BatteryManager.EXTRA_SCALE),
            unplugged = extra(BatteryManager.EXTRA_PLUGGED) == 0 &&
                extra(BatteryManager.EXTRA_STATUS) == BatteryManager.BATTERY_STATUS_DISCHARGING,
            healthy = intent.getBooleanExtra(BatteryManager.EXTRA_PRESENT, false) &&
                extra(BatteryManager.EXTRA_HEALTH) == BatteryManager.BATTERY_HEALTH_GOOD,
            cool = pm.currentThermalStatus == PowerManager.THERMAL_STATUS_NONE,
            isPowerSave = pm.isPowerSaveMode,
        )
    }.getOrNull()

    companion object {
        private val thermal = File("/sys/devices/virtual/thermal/thermal_message")
        private val sensor = File(thermal, "board_sensor")
        private val value = File(thermal, "board_sensor_temp")
        fun boardTemperature(): Int? = runCatching {
            DangerSample.parseBoard(sensor.readText(), value.readText())
        }.getOrNull()
    }
}

class DangerResetReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val attempt = intent.getIntExtra(RETRY, 0)
        val result = goAsync()
        Thread {
            try {
                if (!DangerGuard(context).recover(intent.identifier?.takeIf { it.isNotBlank() }, attempt)) {
                    Log.e("DangerReset", "Cannot verify thermal recovery")
                    context.mainExecutor.execute {
                        Toast.makeText(context, R.string.danger_reset_failed, Toast.LENGTH_LONG).show()
                    }
                }
            } finally {
                result.finish()
            }
        }.start()
    }
}
