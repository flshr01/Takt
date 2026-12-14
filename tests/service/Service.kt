// SPDX-License-Identifier: Apache-2.0
package android.app
import android.content.*
open class Service:Context(){
    companion object { const val START_STICKY=1 }
    open fun onCreate(){}
    open fun onDestroy(){}
    open fun onBind(intent:Intent?):android.os.IBinder? =null
    open fun onStartCommand(intent:Intent?,flags:Int,startId:Int)=0
}
class KeyguardManager {var isKeyguardLocked=false}

class PendingIntent {
    companion object {
        const val FLAG_IMMUTABLE = 1
        fun getActivity(context: Context, code: Int, intent: Intent, flags: Int): PendingIntent {
            check(flags == FLAG_IMMUTABLE)
            return PendingIntent()
        }
    }
}
