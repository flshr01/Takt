package android.provider

object Settings {
    object Global {
        const val BOOT_COUNT = "boot_count"
        fun getInt(resolver: Int, key: String, fallback: Int): Int =
            if (key == BOOT_COUNT) resolver else fallback
    }
}
