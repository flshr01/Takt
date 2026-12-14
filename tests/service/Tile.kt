// SPDX-License-Identifier: Apache-2.0
package android.service.quicksettings

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context

open class TileService : Context() {
    val qsTile: Tile? = Tile()
    var opened = 0
    fun startActivityAndCollapse(intent: PendingIntent) { opened++ }
    open fun onStartListening() {}
    open fun onStopListening() {}
    open fun onClick() {}
    fun getString(id: Int) = id.toString()
    companion object { fun requestListeningState(c: Context, n: ComponentName) {} }
}

class Tile {
    var label = ""
    var subtitle = ""
    var state = 0
    fun updateTile() {}
    companion object {
        const val STATE_INACTIVE = 1
        const val STATE_ACTIVE = 2
    }
}
