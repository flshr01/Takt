package android.os

object BatteryManager {
    const val EXTRA_LEVEL = "level"
    const val EXTRA_SCALE = "scale"
    const val EXTRA_PLUGGED = "plugged"
    const val EXTRA_STATUS = "status"
    const val EXTRA_PRESENT = "present"
    const val EXTRA_HEALTH = "health"
    const val BATTERY_STATUS_DISCHARGING = 3
    const val BATTERY_HEALTH_GOOD = 2
}
object Build { const val DEVICE = "peridot" }
class PowerManager {
    var isPowerSaveMode = false
    var currentThermalStatus = THERMAL_STATUS_NONE
    companion object { const val THERMAL_STATUS_NONE = 0 }
}
object SystemClock {
    @Volatile var now = 0L
    fun elapsedRealtime() = now
}
abstract class FileObserver(val f: java.io.File, val mask: Int) {
    abstract fun onEvent(event: Int, path: String?)
    fun startWatching(){ watcher = this }
    fun stopWatching(){ watcher = null }
    companion object {
        const val MODIFY = 2
        var watcher: FileObserver? = null
    }
}
