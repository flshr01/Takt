package android.os

object SystemClock {
    var now = 0L
    fun uptimeMillis() = now
    fun elapsedRealtime() = now
}
