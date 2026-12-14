package com.grewal.notgamemode
import com.grewal.notgamemode.TouchFeatureManager as T
import android.view.MotionEvent
import android.graphics.Canvas
object R {
    object color {
        const val accent=7
        const val note=8
    }
    object string {
        const val test_rate=1
        const val test_stats=2
        const val test_keep=3
        const val test_hint=4
        const val test_single=5
        const val test_result=6
    }
}
private const val game = T.TOUCH_GAME_MODE
private const val fast = T.TOUCH_SUPER_REPORT
private const val orient = T.TOUCH_PANEL_ORIENTATION
private const val expert = T.TOUCH_EXPERT_MODE
private val initial = T.TUNING_RANGES.mapValues { it.value.def } +
    mapOf(game to 0, fast to 0, orient to 0, expert to 0)
private class Panel:TouchBackend {
    val regs=initial.toMutableMap()
    val writes=mutableListOf<Pair<Int,Int>>()
    var refuse:Int? = null
    var silent:Int? = null
    var available=true
    override fun isAvailable()=available
    override fun gameMode() = regs[game]
    override fun snapshot() = regs.toMap()
    override fun setModeValue(mode:Int,value:Int){
        writes += mode to value
        check(refuse!=mode)
        if(mode==silent)return
        regs[mode]=value
        if (mode in T.TUNING_RANGES && mode != T.TOUCH_EDGE_FILTER) regs[expert]=0
    }
}
private fun exercise(name:String,actual:Any?,expected:Any?){
    check(actual==expected){"$name expected $expected, observed $actual"}
    println("$name -> $actual")
}
private fun TouchTestView.readout():List<String> {
    val c=Canvas()
    onDraw(c)
    return c.labels.take(2)
}
private fun TouchTestView.simulate120Hz() {
    onTouchEvent(MotionEvent(0, 1000))
    for (i in 1..120) onTouchEvent(MotionEvent(2,1000L+1000L*i/120L))
}
fun main(){
    val manual=TouchOptions(enabled=true,fast=true,values=mapOf(T.TOUCH_UP_THRESHOLD to 1))
    run {
        val panel=Panel()
        val session=TouchSession(panel)
        session.update(manual,1)
        val first=panel.writes.size
        repeat(30) { session.update(manual,1) }
        exercise("T0 control, writes in 30 unchanged polls", panel.writes.size-first,0)
        session.update(manual,2)
        exercise("T0 control, rotation changes only orientation",panel.writes.drop(first),listOf(orient to 2))
        session.restore()
        exercise("T0 control, clean restore returns original state",panel.regs==initial,true)
    }
    run {
        val panel=Panel()
        val session=TouchSession(panel)
        panel.refuse=game
        session.update(manual,1)
        exercise("T1 rejected game leaves original state",panel.regs,initial)
        panel.writes.clear()
        repeat(30) { session.update(manual,1) }
        exercise("T1 bounded retries in 30 polls",panel.writes.size,4)
        exercise("T1 writes to other nodes in 30 polls",panel.writes.count{it.first!=game},0)
        panel.refuse=null
        repeat(16) { session.update(manual,1) }
        exercise("T1 recovered after temporary rejection",listOf(panel.regs[game],panel.regs[fast]),listOf(1,1))
        check(session.restore() && panel.regs==initial)
        panel.silent=game
        session.update(manual,1)
        exercise("T1 ignored enable leaves original state",panel.regs,initial)
    }
    run {
        val panel=Panel()
        val session=TouchSession(panel)
        session.update(manual,1)
        panel.refuse=orient
        panel.writes.clear()
        session.update(manual,2)
        panel.refuse=null
        session.update(manual,2)
        exercise("T2 only orientation retried",panel.writes,listOf(orient to 2,orient to 2))
        check(session.restore() && panel.regs==initial)
    }
    for (ignored in listOf(false,true)) {
        val panel=Panel()
        val session=TouchSession(panel)
        session.update(manual,1)
        val test=if(ignored) "T4" else "T3"
        if (ignored) panel.silent=fast else panel.refuse=fast
        exercise("$test restore requiring retry",session.restore(),false)
        exercise("$test other nodes restored first",panel.regs,initial+(fast to 1))
        panel.refuse=null
        panel.silent=null
        panel.writes.clear()
        check(session.restore() && panel.regs==initial)
        exercise("$test subsequent restore only touches affected node",panel.writes,listOf(fast to 0))
    }
    run {
        val panel=Panel()
        val session=TouchSession(panel)
        session.update(manual,1)
        val tuned=panel.regs.toMap()
        panel.regs.putAll(initial)
        panel.writes.clear()
        repeat(30) {session.update(manual,1)}
        exercise("T5 simulated panel reset recovers changed values only",panel.regs,tuned)
        exercise("T5 number of writes",panel.writes.size,tuned.count{(k,v)->initial[k]!=v})
        panel.regs.putAll(initial)
        panel.writes.clear()
        repeat(30) {session.update(manual,1)}
        exercise("T5 repeated override yields without further commands",panel.writes.size,0)
        exercise("T5 retain external setting",panel.regs,initial)
    }
    run {
        val panel=Panel()
        val session=TouchSession(panel)
        session.update(manual,1)
        panel.regs[orient]=3
        repeat(30){ session.update(manual,1) }
        exercise("T5 external control is respected",panel.regs,initial+(orient to 3))
    }
    run {
        val prefs=android.content.SharedPreferences()
        val panel=Panel()
        val store=TouchRecovery(prefs,11)
        val session=TouchSession(panel,store)
        session.update(manual,1)
        repeat(15){ session.update(manual,1) }
        exercise("T6 one persisted snapshot for stable settings",prefs.commits,1)
        exercise("T6 discard old boot",TouchRecovery(prefs,12).load(),null)
        panel.available=false
        val restarted=TouchSession(panel,TouchRecovery(prefs,11))
        exercise("T6 inaccessible panel retains recovery state",restarted.restore(),false)
        check(store.load()!=null)
        panel.available=true
        restarted.update(null,1)
        exercise("T6 service restart restores original state",panel.regs,initial)
        exercise("T6 journal cleared on success",store.load(),null)
        prefs.fail=true
        session.update(null,1)
        panel.writes.clear()
        TouchSession(panel,store).update(manual,1)
        exercise("T6 cannot journal, no writes",panel.writes.size,0)
    }
    run {
        val prefs=android.content.SharedPreferences()
        val panel=Panel()
        val session=TouchSession(panel,TouchRecovery(prefs,11))
        session.update(manual,1)
        panel.refuse=orient
        session.update(manual,2)
        panel.refuse=null
        check(TouchSession(panel,TouchRecovery(prefs,11)).restore())
        exercise("T6 rejected new orientation still unwinds old orientation",panel.regs,initial)
    }
    run {
        val prefs=android.content.SharedPreferences()
        val panel=Panel()
        panel.regs[expert]=2
        val session=TouchSession(panel,TouchRecovery(prefs,11))
        session.update(manual,1)
        session.update(manual.copy(preset=3),1)
        panel.silent=expert
        check(!session.restore())
        check(panel.regs[expert]==0)
        panel.silent=null
        check(TouchSession(panel,TouchRecovery(prefs,11)).restore())
        exercise("T6 interrupted preset recovery",panel.regs,initial + (expert to 2))
    }
    run {
        val panel=Panel()
        val session=TouchSession(panel)
        session.update(manual,1)
        panel.regs[expert]=3
        check(session.restore())
        exercise("T5 leave external hardware preset active",panel.regs[expert],3)
    }
    run {
        val random=kotlin.random.Random(5172)
        val restored = (1..500).count { trial ->
            val prefs=android.content.SharedPreferences()
            val journal=TouchRecovery(prefs,11)
            val panel=Panel()
            val baseline=T.TUNING_RANGES.mapValues { (_,range) -> random.nextInt(range.min,range.max+1) } +
                mapOf(orient to random.nextInt(4),expert to random.nextInt(4),
                    game to random.nextInt(2),fast to random.nextInt(2))
            panel.regs.putAll(baseline)
            val session=TouchSession(panel,journal)
            repeat(4) {
                panel.refuse=baseline.keys.random(random)
                val filters=T.TUNING_RANGES.mapValues { (_,range) -> random.nextInt(range.min,range.max+1) }
                session.update(TouchOptions(true,random.nextBoolean(),random.nextInt(4),filters),random.nextInt(4))
            }
            panel.refuse=baseline.keys.random(random)
            session.restore()
            panel.refuse=null
            val restarted=TouchSession(panel,TouchRecovery(prefs,11))
            check(restarted.restore() && panel.regs==baseline) {
                "case $trial expected $baseline, saw "+panel.regs
            }
            panel.regs==baseline
        }
        exercise("T6 randomized failed writes and restart",restored,500)
    }
    run {
        val v=TouchTestView(android.content.Context(), 14f)
        v.simulate120Hz()
        exercise("T7 synthetic 120 Hz",v.readout()[0],"120")
        val liveCanvas = Canvas()
        v.onDraw(liveCanvas)
        exercise("T7 tracking marker on the touch surface", liveCanvas.circles.takeLast(3), listOf(20f,13f,5f))
        v.onTouchEvent(MotionEvent(2,5000))
        exercise("T7 first move after pause",v.readout()[0],"—")
        v.onTouchEvent(MotionEvent(2,5030,listOf(5010L,5020L)))
        exercise("T7 too short to measure",v.readout()[0],"—")
        for (i in 1..12) {
            val start = 5030L + (i-1)*20L
            v.onTouchEvent(MotionEvent(2,start+20,listOf(start+5,start+10,start+15),
                resampledHistory=setOf(0,2)))
            v.onTouchEvent(MotionEvent(2,start+20))
            v.onTouchEvent(MotionEvent(2,start+22,synthetic=true))
        }
        exercise("T7 history, resampling and duplicate timestamps",v.readout()[0],"100")
        v.onTouchEvent(MotionEvent(1,5271))
        exercise("T7 last stable result kept on UP",v.readout()[0],"100")
        check(v.contentDescription?.contains("100") == true)
        val idleCanvas = Canvas()
        v.onDraw(idleCanvas)
        exercise("T7 released touch keeps only the two guide rings", idleCanvas.circles.size, 2)
        v.height = 88
        exercise("T7 compact test keeps the reading without overlapping labels", v.readout(), listOf("100"))
        check(v.timer==null)
        v.setReady(false)
        check(v.contentDescription == null)
        v.simulate120Hz()
        exercise("T7 no events during a mode change",v.readout()[0],"—")
        v.setReady(true)
        v.onTouchEvent(MotionEvent(2,5300))
        exercise("T7 a fresh DOWN is required",v.readout()[0],"—")
        v.simulate120Hz()
        android.os.SystemClock.now=3000
        v.timer!!.run()
        exercise("T7 expiry with finger resting",v.readout()[0],"—")
        v.onTouchEvent(MotionEvent(3,3001))
        check(v.timer==null)
    }
    run {
        val v=TouchTestView(android.content.Context(), 14f)
        v.onTouchEvent(MotionEvent(0,1000))
        for(i in 1..10) v.onTouchEvent(MotionEvent(2,1000L+i*125L))
        exercise("T8 steady 8 Hz",v.readout()[0],"8")
        v.onDetachedFromWindow()
        check(v.timer==null)
    }
    for (hz in listOf(240,480)) {
        val v=TouchTestView(android.content.Context(), 14f)
        v.onTouchEvent(MotionEvent(0,1000))
        for(i in 1..hz) {
            val ns=1_000_000_000L+i*1_000_000_000L/hz
            v.onTouchEvent(MotionEvent(2,ns/1_000_000L,eventTimeNanos=ns))
        }
        exercise("T8 nanosecond timestamps $hz Hz",v.readout()[0],hz.toString())
        v.onTouchEvent(MotionEvent(5,2010,pointerCount=2))
        exercise("T8 reject multiple fingers",v.readout()[0],"—")
    }
    run {
        val panel=Panel()
        val session=TouchSession(panel)
        val normal=manual.copy(fast=false)
        check(session.update(normal,0,probeRate=true))
        check(panel.writes.last()==(fast to 0))
        repeat(40) { session.update(normal,0) }
        exercise("T8 explicit 240 command even on cached zero, once",
            panel.writes.count { it.first==fast },1)
        check(session.confirmsTest(normal) && !session.confirmsTest(manual))
        panel.silent=fast
        session.update(manual,0)
        check(!session.confirmsTest(manual))
        panel.silent=null
        session.update(manual,0)
        check(session.confirmsTest(manual))
        panel.regs[fast]=0
        check(!session.confirmsTest(manual))
        check(session.restore())
        exercise("T8 stale or rejected rate is never confirmed",panel.regs,initial)
    }
    run {
        val panel=Panel()
        val session=TouchSession(panel)
        val system=TouchOptions()
        panel.available=false
        check(!session.preview(system,0,false,true))
        panel.available=true
        panel.regs[game]=1
        panel.regs[fast]=1
        check(session.preview(system,0,false,true))
        exercise("T10 baseline checks a readable panel without claiming its switches",panel.writes.size,0)
        panel.available=false
        check(!session.preview(system,0,false,false))
    }
    run {
        val panel=Panel()
        val session=TouchSession(panel)
        panel.regs.remove(fast)
        check(!session.preview(manual,0,true,true))
        check(session.preview(manual.copy(fast=false),0,false,true))
        exercise("T10 panel without rate control can test game mode",panel.regs[game],1)
        check(panel.writes.none { it.first==fast })
        check(session.restore())
    }
    run {
        val panel=Panel()
        val session=TouchSession(panel)
        check(session.preview(manual,1,true,true))
        panel.writes.clear()
        repeat(24) { check(session.preview(manual,1,true,false)) }
        exercise("T10 preview polls only verify the requested state",panel.writes.size,0)
        check(session.preview(manual,2,true,false))
        exercise("T10 rotation does not repeat the rate request",panel.writes,listOf(orient to 2))
        panel.regs[orient]=3
        panel.writes.clear()
        check(!session.preview(manual,2,true,false))
        exercise("T10 a conflict stops confirmation without reasserting",panel.writes.size,0)
        check(!session.preview(manual,2,true,true))
        check(panel.regs[orient]==3)
        check(session.preview(manual,2,true,true))
        exercise("T10 explicit retry after yielding accepts the same rate",panel.regs[fast],1)
        check(session.restore())
        exercise("T10 retry restores the last external orientation",panel.regs,initial+(orient to 3))
    }
    run {
        val parsed=SysfsTouchBackend.parseFilters("edge[04]: 9999999999\n expert[06]: 2\n bad[9999999999]: 1\n filter[00]: 20")
        exercise("T9 out-of-range rows discarded",parsed,mapOf(expert to 2))
        exercise("T9 malformed numeric suffix ignored",
            SysfsTouchBackend.parseFilters("fake[01]: 2broken\nedge[04]: 2"),
            mapOf(T.TOUCH_EDGE_FILTER to 2))
    }
}
