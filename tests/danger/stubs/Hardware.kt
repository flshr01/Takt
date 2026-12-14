package com.grewal.notgamemode

object R { object string { const val danger_reset_failed = 1 } }
object ThermalProfile {
    const val NORMAL = 0
    const val ECO = 1
    const val NO_LIMITS = 6
    const val NAVIGATION = 10
    const val VIDEO = 11
    const val CAMERA = 15
    const val GAME = 19
    @Volatile var current = GAME
    var temp = "31000"
    var unreadable = false
    var beforeWrite: (() -> Unit)? = null
    fun isAvailable() = true
    fun read(): Int? = current.takeUnless { unreadable }
    fun apply(scenario:Int): Boolean {
        if (scenario == NO_LIMITS) beforeWrite?.invoke()
        current = scenario
        return read() == scenario
    }
}
// Same-package extension hides kotlin.io.readText in the test build only.
// run.sh checks the compiled bytecode before allowing the test to execute.
fun java.io.File.readText(): String = when (name) {
    "board_sensor" -> "VIRTUAL-SENSOR0"
    "board_sensor_temp" -> ThermalProfile.temp
    else -> error("Unexpected file access")
}
