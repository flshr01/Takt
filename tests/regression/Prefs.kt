package android.content

/** Fake device protected Context. Real package manager and sysfs are intentionally never used. */
class Context {
    val contentResolver: android.content.ContentResolver get() = error("unexpected boot count read")
    val noBackupFilesDir: java.io.File get() = error("unexpected kernel journal")
    companion object { const val MODE_PRIVATE = 0 }
    val data = SharedPreferences()
    val applicationContext: Context get() = this
    val battery = android.os.BatteryManager()
    val power = android.os.PowerManager()
    fun <T> getSystemService(key: Class<T>): T? = when (key) {
        android.os.PowerManager::class.java -> key.cast(power)
        android.os.BatteryManager::class.java -> key.cast(battery)
        else -> null
    }
    val packageManager: android.content.pm.PackageManager get() = error("Unexpected package query")
    var protected = 0
    fun createDeviceProtectedStorageContext(): Context { protected++; return this }
    fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
        check(protected > 0 && mode == MODE_PRIVATE && name == "game_mode")
        return data
    }
}
class SharedPreferences {
    val data = mutableMapOf<String,Any>()
    var applies = 0
    val listeners = mutableSetOf<OnSharedPreferenceChangeListener>()
    fun interface OnSharedPreferenceChangeListener {
        fun onSharedPreferenceChanged(source: SharedPreferences, key: String?)
    }
    fun registerOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener) {
        listeners.add(listener)
    }
    fun unregisterOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener) {
        listeners.remove(listener)
    }
    @Suppress("UNCHECKED_CAST")
    fun getStringSet(k: String, d: Set<String>?) = data[k] as Set<String>? ?: d
    fun contains(k: String) = k in data
    fun getString(k: String, d: String?) = data[k] as String? ?: d
    fun getInt(k: String, d: Int) = data[k] as Int? ?: d
    fun getBoolean(k: String, d: Boolean) = data[k] as Boolean? ?: d
    fun edit() = Editor()
    inner class Editor {
        private val changes = mutableMapOf<String,Any?>()
        fun putBoolean(k: String, v: Boolean) = apply { changes[k]=v }
        fun putInt(k: String, v: Int) = apply { changes[k]=v }
        fun putString(k: String, v: String) = apply { changes[k]=v }
        fun putStringSet(k: String, v: Set<String>) = apply { changes[k]=v.toSet() }
        fun remove(k: String) = apply { changes[k]=null }
        fun apply() {
            applies++
            val modified = changes.keys.filter { changes[it] != data[it] }
            changes.forEach { (k, v) -> if(v != null) data[k]=v else data.remove(k) }
            modified.forEach { k -> listeners.toList().forEach { it.onSharedPreferenceChanged(this@SharedPreferences, k) } }
        }
    }
}
