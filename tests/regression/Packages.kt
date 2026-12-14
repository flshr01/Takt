package android.content.pm

class ApplicationInfo(val packageName: String, val category: Int, val flags: Int=0, var sourceDir: String?=null, val splitSourceDirs:Array<String>?=null, val nativeLibraryDir:String?=null, val metaData: Map<String,String>?=null) {
    companion object {
        const val FLAG_SYSTEM=1
        const val CATEGORY_UNDEFINED=-1
        const val CATEGORY_GAME=0
        const val CATEGORY_VIDEO=2
        const val CATEGORY_MAPS=6
    }
}
class ActivityInfo(val packageName:String)
class ResolveInfo(val activityInfo:ActivityInfo)
class PackageManager {
    companion object {const val GET_META_DATA = 128; const val MATCH_DEFAULT_ONLY = 65536}
    class NameNotFoundException : Exception()
    var camera="local.camera"
    val apps=mutableMapOf<String, ApplicationInfo>()
    fun getApplicationInfo(pkg:String, flags:Int): ApplicationInfo {
        check(flags==GET_META_DATA)
        return apps[pkg]?:throw NameNotFoundException()
    }
    fun queryIntentActivities(intent:android.content.Intent,flags:Int):List<ResolveInfo> {
        check(flags==MATCH_DEFAULT_ONLY && intent.action.isNotEmpty())
        return listOf(ResolveInfo(ActivityInfo(camera)))
    }
}
