// SPDX-License-Identifier: Apache-2.0
package android.content

import android.app.ActivityManager
import android.app.KeyguardManager
import android.app.usage.UsageStatsManager
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.PowerManager
import android.os.UserManager

open class Context {
    companion object { const val MODE_PRIVATE = 0; const val RECEIVER_NOT_EXPORTED = 4 }
    val packageName = "com.grewal.notgamemode"
    val pm = PowerManager()
    val events = UsageStatsManager()
    val tasks = ActivityManager()
    val lock = KeyguardManager()
    val fakeUsers = UserManager()
    var data = SharedPreferences()
    var privileged = true
    fun getUserId() = 0
    fun checkSelfPermission(permission: String) = if (privileged) 0 else -1
    fun createDeviceProtectedStorageContext() = this
    fun getSharedPreferences(name: String, mode: Int) = data
    fun <T> getSystemService(c: Class<T>): T? = c.cast(when (c) {
        UserManager::class.java -> fakeUsers
        KeyguardManager::class.java -> lock
        PowerManager::class.java -> pm
        DisplayManager::class.java -> DisplayManager()
        UsageStatsManager::class.java -> events
        ActivityManager::class.java -> tasks
        else -> error(c.name)
    })
    val mainExecutor = java.util.concurrent.Executor { it.run() }
    val receivers = mutableMapOf<BroadcastReceiver, IntentFilter>()
    fun registerReceiver(b: BroadcastReceiver, filter: IntentFilter, flags: Int) {
        check(flags == RECEIVER_NOT_EXPORTED)
        receivers[b] = filter
    }
    var battery: Intent? = Intent(Intent.ACTION_BATTERY_CHANGED).apply { plugged = 0 }
    var batteryDenied = false
    fun registerReceiver(b: BroadcastReceiver?, filter: IntentFilter): Intent? {
        check(b == null && filter.actions.single() == Intent.ACTION_BATTERY_CHANGED)
        if (batteryDenied) throw SecurityException("battery snapshot unavailable")
        return battery
    }
    fun broadcast(action: String, scheme: String? = null) {
        val match = receivers.filterValues { action in it.actions && it.scheme == scheme }
        match.keys.single().onReceive(this, Intent(action))
    }
    fun unregisterReceiver(b: BroadcastReceiver) { check(receivers.remove(b) != null) }
    fun startService(i: Intent) {}
}

abstract class BroadcastReceiver { abstract fun onReceive(context: Context, intent: Intent) }
class ComponentName(val packageName: String) {
    constructor(c: Context, t: Class<*>) : this(c.packageName)
}
class IntentFilter(action: String? = null) {
    val actions = mutableSetOf<String>().apply { if (action != null) add(action) }
    var scheme: String? = null
    fun addAction(a: String) { actions.add(a) }
    fun addDataScheme(s: String) { scheme = s }
}
class Intent(val action: String) {
    data class PackageUri(val schemeSpecificPart: String)
    var data: PackageUri? = null
    var replacing = false
    var plugged: Int? = null
    fun getIntExtra(k: String, fallback: Int) =
        if (k == BatteryManager.EXTRA_PLUGGED) plugged ?: fallback else fallback
    fun getBooleanExtra(k: String, fallback: Boolean) = if (k == EXTRA_REPLACING) replacing else fallback
    constructor(c: Context, t: Class<*>) : this("")
    companion object {
        const val ACTION_BATTERY_CHANGED = "battery"
        const val ACTION_POWER_CONNECTED = "plug"
        const val ACTION_POWER_DISCONNECTED = "unplug"
        const val ACTION_SCREEN_OFF = "off"
        const val ACTION_SCREEN_ON = "on"
        const val ACTION_USER_PRESENT = "present"
        const val ACTION_USER_UNLOCKED = "unlock"
        const val EXTRA_REPLACING = "replacing"
        const val ACTION_PACKAGE_ADDED = "added"
        const val ACTION_PACKAGE_REMOVED = "removed"
        const val ACTION_PACKAGE_CHANGED = "changed"
    }
}
