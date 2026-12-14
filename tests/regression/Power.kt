// SPDX-License-Identifier: Apache-2.0
package android.os

class PowerManager {
    companion object { const val THERMAL_STATUS_NONE = 0 }
    var currentThermalStatus = 0
    var isPowerSaveMode = false
}
class BatteryManager { var isCharging = false }
