// SPDX-License-Identifier: Apache-2.0
package android.util

// Failing return codes and thrown errors are deliberately injected.
class BoostFramework(val context: android.content.Context) {
    fun perfLockAcquire(duration: Int, vararg resources: Int): Int {
        check(resources.isNotEmpty())
        if (denyAcquire) return -1
        heldUntil = now + duration
        return 48
    }
    fun perfLockRelease(): Int {
        releases++
        if (throwOnRelease) error("Simulated vendor service death")
        return releaseStatus
    }
    companion object {
        var denyAcquire = false
        var releaseStatus = -1
        var throwOnRelease = false
        var releases = 0
        var now = 0L
        var heldUntil = 0L
    }
}
