// SPDX-License-Identifier: Apache-2.0
package android.util

/** Mirror the two public signatures from the target Android 17 framework. */
class BoostFramework(val context: android.content.Context) {
    init { creations++ }
    fun perfLockAcquire(duration: Int, vararg resources: Int): Int {
        last = duration to resources.toList()
        return response
    }
    fun perfLockRelease(): Int { releases++; return 0 }

    companion object {
        var creations = 0
        var releases = 0
        var response = 45
        var last: kotlin.Pair<Int, List<Int>>? = null
    }
}
