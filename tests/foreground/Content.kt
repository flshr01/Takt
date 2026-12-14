// SPDX-License-Identifier: Apache-2.0
package android.content

import android.app.ActivityManager
import android.app.usage.UsageStatsManager

class ComponentName(val packageName: String)
class Context(val privileged: Boolean = true) {
    val tasks = ActivityManager()
    val usage = UsageStatsManager()
    var tasksAvailable = true
    fun getUserId() = 0
    fun checkSelfPermission(permission: String): Int {
        check(permission == "android.permission.REAL_GET_TASKS")
        return if (privileged) 0 else -1
    }
    fun <T> getSystemService(token: Class<T>): T? = token.cast(when (token) {
        ActivityManager::class.java -> tasks.takeIf { tasksAvailable }
        UsageStatsManager::class.java -> usage
        else -> null
    })
}
