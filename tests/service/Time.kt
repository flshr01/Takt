// SPDX-License-Identifier: Apache-2.0
package android.os
class PowerManager {
    fun interface OnThermalStatusChangedListener { fun notify(status:Int) }
    var listener: OnThermalStatusChangedListener? = null
    fun addThermalStatusListener(t:OnThermalStatusChangedListener){ listener=t }
    fun removeThermalStatusListener(t:OnThermalStatusChangedListener){ check(listener===t); listener=null }
    var isInteractive=true
    companion object { const val THERMAL_STATUS_NONE=0; const val ACTION_POWER_SAVE_MODE_CHANGED="saver" }
}
object BatteryManager { const val EXTRA_PLUGGED = "plugged" }
class UserManager {var isUserUnlocked=true}
interface IBinder
object SystemClock {var time=100000L;fun elapsedRealtime()=time}
class HandlerThread(tag:String) {val looper=0;fun start(){};fun quitSafely(){} }
class Handler(looper:Int) {
    companion object {val queue=mutableListOf<Pair<Runnable,Long>>()}
    fun hasCallbacks(r:Runnable)=queue.any{it.first===r}
    fun removeCallbacks(r:Runnable){queue.removeAll{it.first===r}}
    fun post(r:Runnable)=postDelayed(r,0)
    fun postDelayed(r:Runnable,ms:Long)=queue.add(r to (SystemClock.time+ms))
}
