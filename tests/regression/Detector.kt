package com.grewal.notgamemode

import android.content.Context
import android.content.pm.ApplicationInfo
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.io.File

fun main(){
    val ctx=Context()
    val pm=ctx.packageManager
    var tested=0
    fun checkPkg(pkg:String?,expected:Int){
        val found = ThermalProfile.forPackage(ctx, pkg)
        check(found==expected){ "classification failed for "+pkg+": expected "+expected+" got "+found }
        println("ok "+pkg+" -> "+found)
        tested++
    }
    fun fakeZip(key:String, entry:String):String {
        val f=File(key+".apk")
        ZipOutputStream(f.outputStream()).use{ stream ->
            stream.putNextEntry(ZipEntry(entry));stream.write(byteArrayOf(1));stream.closeEntry()
        }
        return f.path
    }
    fun install(app:ApplicationInfo){pm.apps[app.packageName]=app}
    val game=fakeZip("unity", "lib/arm64-v8a/libunity.so")
    val ordinary=fakeZip("ordinary","assets/libunity.so")
    val games=mapOf("com.google.android.gms.games.APP_ID" to "app")
    File("lib").mkdir();File("lib/libUE4.so").writeText("fixture")
    install(ApplicationInfo("local.video",2,sourceDir=game))
    install(ApplicationInfo("local.map",6))
    install(ApplicationInfo("local.game",0))
    install(ApplicationInfo("local.social",4,sourceDir=game))
    install(ApplicationInfo("local.unknown",-1,sourceDir=ordinary))
    install(ApplicationInfo("local.engine",-1,sourceDir=game))
    install(ApplicationInfo("local.split",-1,sourceDir=ordinary,splitSourceDirs=arrayOf(game)))
    install(ApplicationInfo("local.libs",-1,sourceDir=ordinary,nativeLibraryDir="lib"))
    install(ApplicationInfo("local.meta",-1,sourceDir=ordinary,metaData=games))
    install(ApplicationInfo("local.system",-1,flags=1,sourceDir=game))
    install(ApplicationInfo("local.broken",-1,sourceDir="invalid.apk"))
    checkPkg(null,0);checkPkg("missing",0);checkPkg("local.camera",15);checkPkg("local.video",11)
    checkPkg("local.map",10);checkPkg("local.game",19);checkPkg("local.social",0)
    checkPkg("local.unknown",0);checkPkg("local.engine",19);checkPkg("local.split",19)
    checkPkg("local.libs",19);checkPkg("local.meta",19);checkPkg("local.system",0)
    checkPkg("local.broken",0)
    pm.apps.getValue("local.unknown").sourceDir=game;checkPkg("local.unknown",19)
    fakeZip("invalid", "lib/arm64-v8a/libunity.so")
    checkPkg("local.broken",19)
    pm.camera = "other.camera"
    ThermalProfile.invalidatePackages()
    checkPkg("local.camera",0)
    checkPkg("other.camera",15)
    println(""+tested+" detector checks, 0 failed")
}
