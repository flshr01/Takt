// SPDX-License-Identifier: Apache-2.0
package android.app

import android.content.ComponentName

class ActivityManager {
    var snapshot = listOf<RunningTaskInfo>()
    var denied = false
    class RunningTaskInfo(
        pkg: String?, @JvmField var isFocused: Boolean = true,
        @JvmField var displayId: Int = 0, @JvmField var userId: Int = 0,
        @JvmField var isRunning: Boolean = true, var visible: Boolean = true
    ) {
        @JvmField val topActivity = pkg?.let { ComponentName(it) }
        fun isVisible() = visible
    }
    fun getRunningTasks(max: Int): List<RunningTaskInfo> {
        if (denied) throw SecurityException()
        return snapshot.take(max)
    }
}
