package android.content

import android.app.AlarmManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executor
import java.nio.file.Files
import android.os.BatteryManager
import android.os.PowerManager

class Context {
    val noBackupFilesDir = Files.createTempDirectory("thermal-test-").toFile()
    val mainExecutor = Executor { it.run() }
    fun createDeviceProtectedStorageContext() = this
    val alarms = AlarmManager()
    val power = PowerManager()
    fun <T> getSystemService(cls:Class<T>): T? = when(cls) {
        AlarmManager::class.java -> alarms as T
        PowerManager::class.java -> power as T
        else -> null
    }
    fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter): Intent? =
        Intent(this, Context::class.java)
            .putExtra(BatteryManager.EXTRA_LEVEL, 70)
            .putExtra(BatteryManager.EXTRA_SCALE, 100)
            .putExtra(BatteryManager.EXTRA_PLUGGED, 0)
            .putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_DISCHARGING)
            .putExtra(BatteryManager.EXTRA_PRESENT, 1)
            .putExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_GOOD)
}
class IntentFilter(action: String)
class Intent(context: Context, val owner: Class<*>) {
    var identifier: String? = null
        private set
    fun setIdentifier(value: String) = apply { identifier = value }
    private val values = mutableMapOf<String,Int>()
    fun addFlags(flags:Int) = this
    fun putExtra(name:String, extra:Int) = apply { values[name] = extra }
    fun getIntExtra(name:String, fallback:Int) = values[name] ?: fallback
    fun getBooleanExtra(name:String,fallback:Boolean) = values[name]?.let{it > 0} ?: fallback
    companion object {
        const val FLAG_RECEIVER_FOREGROUND = 1
        const val ACTION_BATTERY_CHANGED = "battery"
    }
}
abstract class BroadcastReceiver {
    private val finished = CountDownLatch(1)
    inner class Result {
        fun finish() = finished.countDown()
    }
    fun goAsync() = Result()
    fun awaitCompletion() = check(finished.await(5, TimeUnit.SECONDS))
    abstract fun onReceive(context: Context, intent: Intent)
}
