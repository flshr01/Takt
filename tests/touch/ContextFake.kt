@file:Suppress("UNUSED_PARAMETER")
package android.content

class Context {
    val packageManager:android.content.pm.PackageManager get()=error("Not part of this test")
    val prefs=SharedPreferences()
    val contentResolver=5
    fun createDeviceProtectedStorageContext()=this
    fun getSharedPreferences(name:String,mode:Int)=prefs
    fun getColor(id:Int) = id
    fun getString(id:Int, vararg args:Any?):String = args.joinToString("/")
    companion object { const val MODE_PRIVATE=0 }
}

class SharedPreferences {
    val data=mutableMapOf<String,Int>()
    var fail=false
    var commits=0
    fun getInt(key:String,fallback:Int)=data[key] ?: fallback
    fun edit()=Editor()
    inner class Editor {
        private val pending=data.toMutableMap()
        fun clear()=apply { pending.clear() }
        fun putInt(name:String,value:Int)=apply { pending[name]=value }
        fun commit():Boolean {
            commits++
            if(fail) return false
            data.clear()
            data.putAll(pending)
            return true
        }
    }
}
