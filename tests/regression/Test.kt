package com.grewal.notgamemode

import android.content.Context
import android.content.SharedPreferences
import com.grewal.notgamemode.TouchFeatureManager as T

private var checks=0
private val failures=mutableListOf<String>()
private fun test(desc:String, pass:Boolean){
    checks++
    if (!pass) failures.add(desc)
    println((if (pass) "ok " else "FAIL ")+desc)
}

private val thermal = mapOf("normal" to 0, "eco" to 1, "navigation" to 10, "video" to 11, "camera" to 15, "game" to 19)
private fun policy() {
    test("intended global menu", ProfilePolicy.global==listOf("auto","eco","normal","game"))
    test("per-app menu includes all supported overrides", ProfilePolicy.individual.toSet()==thermal.keys+"auto")
    for (app in ProfilePolicy.individual + listOf("bad", "no_limits")) {
        val forced = thermal[app]
        for (detected in thermal.values) {
            var calls = 0
            val actual = ProfilePolicy.resolve(app) { calls++; detected }
            check(actual == (forced ?: detected) && calls == (if (forced == null) 1 else 0)) {
                "Thermal selection for $app with detected profile $detected returned $actual ($calls lookups)"
            }
        }
    }
}

private const val game=T.TOUCH_GAME_MODE
private const val fast=T.TOUCH_SUPER_REPORT
private const val expert=T.TOUCH_EXPERT_MODE
private const val rot=T.TOUCH_PANEL_ORIENTATION
private const val edge=T.TOUCH_EDGE_FILTER
private val defaults=T.TUNING_RANGES.mapValues { it.value.def }
private val custom=T.TUNING_RANGES.mapValues { (id,r)->if(id%2==0)r.min else r.max }
private val user=TouchOptions(true,false,0,custom)
private const val phone = GamePrefs.DEVICE
private fun prefs(){
    val ctx=Context()
    val p=GamePrefs(ctx)
    val store=ctx.data
    val a="local.a";val b="local.b";val c="local.c"
    val fresh=AppProfile(touch=TouchOptions(values=defaults))
    test("protected game_mode store reused and empty defaults untouched",
        ctx.protected == 1 && phone == "@phone" && p.forApp(a) == fresh && p.forApp(phone) == fresh &&
            p.mode(phone) == "auto" && p.mode(a) == "inherit" && p.active(null) == AppProfile() &&
            p.active(a) == AppProfile() && store.applies == 0)
    store.data.putAll(mapOf("thermal_mode" to "game","enabled_"+a to true,"super_"+a to false,"expert_"+a to true,"expertpreset_"+a to 2,"custom_packages" to setOf(a,b)))
    custom.forEach { (k,v) -> store.data["tune_"+a+"_"+k]=v }
    test("legacy per-app toggles, preset and filter keys",p.forApp(a)==AppProfile("auto",user.copy(preset=2)))
    test("legacy global and package keys",p.mode(phone) == "custom" &&
        p.forApp(phone).thermal == "game" && p.customPackages == setOf(a,b))
    test("unseen package remains independent",p.forApp(b)==fresh)
    store.data["thermal_mode"]="no_limits";store.data["profile_"+a]="invalid"
    test("retired and invalid profiles fall back to auto without writing",
        p.mode(phone) == "auto" && p.forApp(a).thermal == "auto" && store.applies == 0)
    store.data["expertpreset_"+a]=57;store.data["tune_"+a+"_"+edge]=999
    test("out of bounds stored options clamped",p.forApp(a).touch.preset==3 && p.forApp(a).touch.values[edge]==3)
    val bad=runCatching { p.choose(phone,"camera") }.exceptionOrNull()
    val other=runCatching { p.update(b,AppProfile("no_limits")) }.exceptionOrNull()
    test("unknown global and per-app choices rejected atomically",bad is IllegalArgumentException && other is IllegalArgumentException && store.applies==0)
    val events=mutableListOf<String?>()
    val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, k -> events+=k }
    p.observe(listener)
    p.choose(phone, "eco")
    val notified = events.size
    p.forget(listener)
    p.choose(phone, "balanced")
    test("listeners notified and detached", notified > 0 && events.size == notified && store.listeners.isEmpty())
    val old=p.customPackages
    p.addCustom(c);p.addCustom(c)
    test("custom apps added idempotently and existing snapshots unchanged",p.customPackages==setOf(a,b,c) && old==setOf(a,b))
    val count=store.applies
    val desired=AppProfile("camera",user)
    p.update(a,desired)
    test("save as one preference transaction",store.applies==count+1)
    test("reopening preserves all user preferences",GamePrefs(ctx).forApp(a)==desired)
    val thermalOnly=fresh.copy(thermal="navigation")
    p.update(b,thermalOnly)
    test("thermal-only profiles keep touch disabled",p.forApp(b)==thermalOnly)
    p.update(c,AppProfile(touch=user))
    test("touch-only profiles retain auto thermal mode",p.forApp(c)==AppProfile(touch=user))
    p.reset(a)
    test("reset restores per-app defaults",p.forApp(a)==fresh && p.customPackages.contains(a))
    test("reset only affects the target app",p.forApp(b)==thermalOnly && p.mode(phone)=="balanced")
    p.reset(c,true)
    test("remove clears selected package and settings",p.customPackages==setOf(a,b) && p.forApp(c)==fresh && store.data.keys.none{ it.contains(c) })
    p.update(a, AppProfile("video",TouchOptions(true,true,0,mapOf(edge to -999,T.TOUCH_TOLERANCE to 999))))
    test("out-of-bounds input clamped and unspecified values retain defaults",p.forApp(a).touch.values==defaults+mapOf(edge to 0,T.TOUCH_TOLERANCE to 4))
}

private fun legacyProfiles() {
    val pkg = "test.legacy"
    val blank = AppProfile(touch = TouchOptions(values = defaults))
    for (old in listOf("eco", "normal", "game")) {
        val ctx = Context()
        ctx.data.data["thermal_mode"] = old
        val prefs = GamePrefs(ctx)
        val expected = blank.copy(thermal = old)
        test("legacy $old carries only the thermal choice into the phone profile",
            prefs.mode(phone) == "custom" && prefs.forApp(phone) == expected &&
                prefs.active(null) == expected && prefs.active(pkg) == expected && ctx.data.applies == 0)
        prefs.choose(phone, "auto")
        test("explicit phone auto preserves dormant legacy $old after restart",
            GamePrefs(ctx).active(pkg) == AppProfile() && prefs.forApp(phone) == expected)
        prefs.choose(phone, "custom")
        test("restoring custom reuses the original $old selection", prefs.active(pkg) == expected)
        prefs.reset(phone)
        test("reset cannot resurrect the old $old mode",
            !ctx.data.contains("thermal_mode") && GamePrefs(ctx).mode(phone) == "auto" &&
                prefs.active(null) == AppProfile() && prefs.forApp(phone) == blank)
    }
    for (old in listOf("auto", "", "camera", "plus", "balanced", "inherit", "invalid")) {
        val ctx = Context()
        ctx.data.data["thermal_mode"] = old
        val prefs = GamePrefs(ctx)
        test("old global '$old' defaults to automatic detection",
            prefs.mode(phone) == "auto" && prefs.active(pkg) == AppProfile() && ctx.data.applies == 0)
    }
    val changes = mapOf(
        "profile" to "camera", "gpu_min" to 500_000_000, "gpu_max" to 835_000_000,
        "kp" to 2, "enabled" to true, "zen" to "performance",
    )
    for ((field, value) in changes) {
        val ctx = Context()
        ctx.data.data["thermal_mode"] = "eco"
        ctx.data.data["${field}_$pkg"] = value
        val prefs = GamePrefs(ctx)
        val saved = prefs.forApp(pkg)
        val expectedMode = if (field == "zen") "performance" else "custom"
        test("legacy $field alone creates an independent app choice",
            prefs.mode(pkg) == expectedMode && saved != blank && prefs.active(pkg) == saved &&
                prefs.active(null).thermal == "eco" && ctx.data.applies == 0)
        prefs.choose(pkg, "inherit")
        test("explicit inheritance wins over legacy $field after restart",
            GamePrefs(ctx).active(pkg) == prefs.active(null) && prefs.mode(pkg) == "inherit" &&
                prefs.forApp(pkg).copy(zen = "custom") == saved.copy(zen = "custom"))
    }
    val ctx = Context()
    ctx.data.data.putAll(mapOf(
        "thermal_mode" to "game", "custom_packages" to setOf(pkg), "profile_$pkg" to "auto",
        "kp_$pkg" to 0, "gpu_min_$pkg" to 0, "gpu_max_$pkg" to 0,
        "zen_$pkg" to "custom", "enabled_$pkg" to false, "super_$pkg" to false,
        "expert_$pkg" to true, "expertpreset_$pkg" to 3, "tune_${pkg}_$edge" to 3,
    ))
    val prefs = GamePrefs(ctx)
    test("untuned legacy app and dormant touch fields inherit the phone",
        prefs.mode(pkg) == "inherit" && prefs.active(pkg) == blank.copy(thermal = "game") &&
            prefs.customPackages == setOf(pkg) && ctx.data.applies == 0)
    prefs.update(pkg, blank)
    test("intentional custom defaults remain independent after restart",
        prefs.mode(pkg) == "custom" && GamePrefs(ctx).active(pkg) == blank)
    prefs.reset(pkg)
    test("resetting an app preserves legacy phone choice",
        prefs.mode(pkg) == "inherit" && prefs.active(pkg).thermal == "game")
}

private fun phoneAndAppModes() {
    val ctx = Context()
    val p = GamePrefs(ctx)
    val a = "test.edited"
    val b = "test.other"
    val device = AppProfile("eco", user.copy(preset = 2), GpuRange(maxHz = 835_000_000), 1)
    val app = AppProfile("video", user.copy(fast = true), GpuRange(500_000_000, 950_000_000), 3)
    val choices = setOf("custom", "eco", "balanced", "performance", "plus")
    val clocks = listOf(950_000_000, 835_000_000, 500_000_000)
    test("Zen presets are the shared phone and app choices", ZenProfiles.choices.toSet() == choices)
    test("phone and app menus expose their own fallback and supported thermal scenarios",
        GamePrefs.INHERIT == "inherit" &&
            GamePrefs.modes(phone).first() == "auto" && GamePrefs.modes(phone).toSet() == choices + "auto" &&
            GamePrefs.modes(a).first() == "inherit" && GamePrefs.modes(a).toSet() == choices + "inherit" &&
            GamePrefs.thermalChoices(phone) == ProfilePolicy.global &&
            GamePrefs.thermalChoices(a) == ProfilePolicy.individual)
    val events = mutableListOf<String?>()
    val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> events += key }
    p.observe(listener)
    p.update(phone, device)
    test("every phone change, including touch tuning, invalidates inherited settings",
        events.isNotEmpty() && events.all { GamePrefs.phoneChanged(it) } &&
            GamePrefs.phoneChanged(null) && GamePrefs.phoneChanged("thermal_mode"))
    events.clear()
    p.update(a, app)
    p.forget(listener)
    test("app edits and listing changes do not count as phone changes",
        events.isNotEmpty() && events.none { GamePrefs.phoneChanged(it) } &&
            !GamePrefs.phoneChanged("custom_packages"))
    test("editing a phone affects all inherited apps and the no-foreground case",
        p.active(b) == device && p.active(null) == device && p.active(a) == app &&
            p.mode(phone) == "custom" && p.mode(a) == "custom" && p.customPackages.isEmpty())
    for (mode in choices + "auto") {
        p.choose(phone, mode)
        val fallback = if (mode == "auto") AppProfile() else device.copy(zen = mode)
        test("phone $mode applies to unknown apps and retains dormant settings",
            GamePrefs(ctx).mode(phone) == mode && p.active(null) == fallback && p.active(phone) == fallback &&
                p.active(b) == fallback && p.forApp(phone).copy(zen = "custom") == device)
        for (override in choices + "inherit") {
            p.choose(a, override)
            val after = GamePrefs(ctx)
            val expected = if (override == "inherit") fallback else app.copy(zen = override)
            val selected = after.active(a)
            val resolved = ZenProfiles.resolve(selected, clocks, true)
            val expectedThermal = when (expected.zen) {
                "eco" -> 1
                "balanced" -> 0
                "performance", "plus" -> 19
                else -> thermal[expected.thermal] ?: 15
            }
            test("phone $mode and app $override resolve independently, including after reload",
                after.mode(a) == override && selected == expected && selected.saving == (expectedThermal == 1) &&
                    after.active(b) == fallback &&
                    after.forApp(a).copy(zen = "custom") == app && after.mode(phone) == mode &&
                    ProfilePolicy.resolve(resolved.thermal) { 15 } == expectedThermal)
        }
    }
    val before = ctx.data.data.toMap()
    val writes = ctx.data.applies
    test("a phone profile cannot be a source or target of app copying",
        runCatching { p.copyProfile(a, phone) }.exceptionOrNull() is IllegalArgumentException &&
            runCatching { p.copyProfile(phone, b) }.exceptionOrNull() is IllegalArgumentException &&
            ctx.data.applies == writes && ctx.data.data == before)
    test("phone rejects app-only thermal selections before writing",
        listOf("navigation", "camera", "video").all { value ->
            runCatching { p.update(phone, device.copy(thermal = value)) }.exceptionOrNull() is IllegalArgumentException
        } && ctx.data.applies == writes && ctx.data.data == before)
    for ((target, invalid) in listOf(phone to "inherit", a to "auto", a to "game", phone to "",
            a to "customized", phone to "normal")) {
        val error = runCatching { p.choose(target, invalid) }.exceptionOrNull()
        test("invalid mode '$invalid' for $target leaves storage unchanged",
            error is IllegalArgumentException && ctx.data.applies == writes && ctx.data.data == before)
    }
    p.update(phone, device.copy(zen = "plus"))
    p.update(a, app.copy(zen = "balanced"))
    test("update selects the supplied Zen mode for both targets",
        p.mode(phone) == "plus" && p.mode(a) == "balanced" &&
            p.active(a) == app.copy(zen = "balanced") && p.active(b) == device.copy(zen = "plus"))
    p.choose(a, GamePrefs.INHERIT)
    p.choose(phone, "performance")
    test("both inherited apps follow later phone changes",
        listOf(a,b).all { p.active(it) == device.copy(zen = "performance") })
    p.choose(b, "custom")
    p.reset(phone)
    test("resetting phone preserves an explicit app override and returns inherited apps to auto",
        p.mode(phone) == "auto" && p.active(null) == AppProfile() &&
            p.active(a) == AppProfile() && p.mode(b) == "custom" && p.active(b).resolve(emptyList(), false).thermal == "auto")
}

private fun copyProfiles() {
    val ctx = Context()
    val p = GamePrefs(ctx)
    val a = "test.source"
    val b = "test.destination"
    val source = AppProfile("video", user, GpuRange(500_000_000, 950_000_000), 3)
    val target = AppProfile("camera", TouchOptions(true, true, 2, defaults),
        GpuRange(maxHz = 835_000_000), 1)
    p.update(phone, AppProfile(zen = "eco"))
    p.addCustom(b)
    p.update(a, source)
    p.update(b, target)
    val before = ctx.data.applies
    test("copying onto the same app is a no-op",
        !p.copyProfile(a, a) && p.forApp(a) == source && ctx.data.applies == before)
    p.choose(a, GamePrefs.INHERIT)
    val snapshot = ctx.data.data.toMap()
    val count = ctx.data.applies
    test("inherited sources cannot copy dormant values or change the target",
        !p.copyProfile(a, b) && !p.copyProfile("test.unconfigured", b) &&
            ctx.data.applies == count && ctx.data.data == snapshot && p.active(b) == target)

    p.choose(a, "custom")
    p.choose(b, GamePrefs.INHERIT)
    val writes = ctx.data.applies
    test("manual profile replaces inheritance in one write, including every active field",
        p.copyProfile(a, b) && ctx.data.applies == writes + 1 &&
            GamePrefs(ctx).mode(b) == "custom" && p.active(b) == source)
    p.reset(a)
    p.reset(phone)
    test("a copied manual profile is independent of its source and phone resets",
        p.active(b) == source && p.customPackages == setOf(b))

    for (mode in ZenProfiles.choices) {
        val manual = mode == "custom"
        val expected = if (manual) source else target.copy(zen = mode)
        val fast = expected.touch.fast
        p.update(b, target)
        p.update(a, source.copy(zen = mode))
        test("$mode copies visible touch filters without overwriting hidden profile choices",
            p.copyProfile(a, b) && p.mode(b) == mode &&
                p.active(b) == expected.copy(touch = user.copy(fast = fast)))
        p.choose(b, "custom")
        test("$mode keeps the correct limits and sampling when returning to manual",
            p.active(b) == expected.copy(zen = "custom", touch = user.copy(fast = fast)))

        p.update(b, target)
        p.update(a, source.copy(zen = mode, touch = user.copy(enabled = false)))
        test("$mode disables touch without copying hidden touch preferences",
            p.copyProfile(a, b) &&
                p.active(b) == expected.copy(touch = target.touch.copy(enabled = false)))

        for (preset in 1..3) {
            p.update(b, target.copy(touch = target.touch.copy(enabled = false)))
            p.choose(b, GamePrefs.INHERIT)
            p.update(a, source.copy(zen = mode, touch = user.copy(preset = preset)))
            val touch = TouchOptions(true, fast, preset, defaults + (edge to custom.getValue(edge)))
            test("$mode copies hardware preset $preset and edge while preserving manual filters",
                p.copyProfile(a, b) && GamePrefs(ctx).active(b) == expected.copy(touch = touch))
        }
    }
}

private val base=(defaults + mapOf(game to 0,fast to 1,rot to 2,expert to 2))
private class Panel(start:Map<Int,Int> = base) : TouchBackend {
    var available=true
    var refuse = -1
    var reads=0
    var initial=start.toMap()
    val state=start.toMutableMap()
    val writes=mutableListOf<Pair<Int,Int>>()
    override fun isAvailable()=available
    override fun setModeValue(mode:Int,value:Int){
        if (mode == refuse) error("simulated write rejection")
        writes+=mode to value
        state[mode]=value
        if(mode in T.TUNING_RANGES && mode!=edge && expert in state) state[expert]=0
    }
    override fun gameMode() = state[game]
    override fun snapshot(): Map<Int, Int> {
        reads++
        return state.toMap()
    }
}
private fun session(){
    val table = "filter value\n  up[00]: 3\n  tolerance[01]: 2\n  jitter[02]: 2\n" +
        "tap[03]: 2\n edge[04]: 2\norientation[05]: 0\nexpert[06]: 0\n"
    val parsed = SysfsTouchBackend.parseFilters(table)
    test("Xiaomi rows map orientation and expert separately",parsed == defaults + mapOf(rot to 0,expert to 0))
    test("unsupported and negative filter rows omitted",SysfsTouchBackend.parseFilters(
        "tag[03]: unsupported (-1)\n tag[04]: -1\n tag[06]: 2") == mapOf(expert to 2))
    val rejected=Panel()
    val trial=TouchSession(rejected)
    rejected.refuse=fast
    trial.update(user,0)
    test("rejected change keeps old report rate", rejected.state[fast] == 1)
    rejected.refuse=-1
    trial.update(user,0)
    test("a failed write is retried without changing apps", rejected.state[fast] == 0)
    rejected.refuse=game
    trial.restore()
    test("other controls restore despite one failed write", rejected.state == base + (game to 1))
    rejected.refuse=-1
    trial.restore()
    test("snapshot survives a temporary failure on suspend", rejected.state == base)
    val p=Panel()
    val s=TouchSession(p)
    s.restore();s.update(null,1);s.update(TouchOptions(),2)
    test("idle and disabled profiles never touch panel",p.reads==0 && p.writes.isEmpty())
    p.available=false;s.update(user,0)
    test("unavailable panel ignored",p.reads==0 && p.writes.isEmpty())
    p.available=true;s.update(user,0)
    test("availability returns without restart",p.state==custom + mapOf(game to 1, fast to 0, rot to 0,expert to 0))
    val reads=p.reads
    p.writes.clear()
    repeat(100){s.update(user,0)}
    test("periodic verification without rewrites",p.writes.isEmpty() && (p.reads - reads) in 1..19)
    s.update(user,-1);s.update(user,4)
    test("invalid orientation ignored",p.writes.isEmpty())
    s.update(user,3)
    test("rotation-only change is a single write",p.writes==listOf(rot to 3))
    p.writes.clear()
    val preset=user.copy(fast=true,preset=3)
    val beforePreset = p.reads
    s.update(preset,3)
    test("switching games verifies profile changes", p.reads > beforePreset)
    test("preset preserves edge choice without resetting preset",p.state[expert]==3 && p.state[edge]==custom[edge] && p.state[fast]==1 && p.writes.none { it.first in T.TUNING_RANGES && it.first!=edge })
    s.update(null,0)
    test("leaving last game restores filters, preset, rotation and sample rate",p.state==base)
    p.writes.clear();s.restore();s.update(null,3)
    test("redundant restore is a no-op",p.writes.isEmpty())
    val newBase=base + mapOf(game to 1,fast to 0,rot to 1,expert to 0)
    p.state.putAll(newBase);s.update(preset,3);s.update(user,0);s.update(TouchOptions(),1)
    test("later session captures new baseline and restores on disable",p.state==newBase)
    val absent=Panel(base - fast - expert - rot - edge);val partial=TouchSession(absent)
    partial.update(preset,2)
    test("missing expert mode falls back to manual",absent.state[game]==1 && custom.all { (k,v)->k==edge || absent.state[k]==v })
    partial.restore()
    test("unreadable modes skipped on entry and restore",absent.state==absent.initial && absent.writes.all { it.first in absent.initial })
    val negative=Panel(base+mapOf(fast to -1,edge to -22))
    val neg=TouchSession(negative)
    neg.update(user,2);neg.restore()
    test("negative capabilities skipped",negative.writes.none{ it.first==fast || it.first==edge })
    var badMode=true
    for(initial in listOf(base-game,base+mapOf(game to -2),base+mapOf(game to 2))) {
        val broken=Panel(initial);val active=TouchSession(broken)
        active.update(user,0);active.restore()
        badMode=badMode && broken.writes.isEmpty()
    }
    test("missing or invalid game-mode baseline blocks all writes",badMode)
    val clamp=Panel();val cs=TouchSession(clamp)
    cs.update(user.copy(preset=4,values=mapOf(edge to 999,T.TOUCH_UP_THRESHOLD to -42)),0)
    test("invalid preset uses manual and clamps values",clamp.state[edge]==3 && clamp.state[T.TOUCH_UP_THRESHOLD]==0 && clamp.state[expert]==0)
    cs.restore();test("clamped session still restores original state",clamp.state==base)
    val r=kotlin.random.Random(70631)
    var ok=true
    repeat(500) {
        val baseline=T.TUNING_RANGES.mapValues{(_,range)->r.nextInt(range.min,range.max+1)} +
            mapOf(rot to r.nextInt(4),game to r.nextInt(2),fast to r.nextInt(2),expert to r.nextInt(4))
        val driver=Panel(baseline);val run=TouchSession(driver)
        repeat(r.nextInt(1,7)){
            run.update(TouchOptions(true,r.nextBoolean(),r.nextInt(4),if(r.nextBoolean()) custom else defaults),r.nextInt(4))
        }
        run.restore()
        ok=ok && driver.state==baseline
    }
    test("500 randomized game sequences restore their panel baselines",ok)
}
private fun manualFields() {
    val ctx = Context()
    val p = GamePrefs(ctx)
    val phone = GamePrefs.DEVICE
    val app = "test.newgame"
    val clone = "test.other"
    val table = listOf(950000000, 736000000, 500000000)
    fun appNow() = GamePrefs(ctx).active(app).resolve(table, true)
    p.choose(phone, "eco")
    p.choose(app, "custom")
    val new = p.active(app)
    test("A3 untouched Manual preserves all Eco settings including kernel and GPU cap",
        new.inherited == Field.all && appNow().let { it.saving && it.thermal == "eco" &&
            it.gpu == GpuRange(maxHz = table.last()) && it.kernelMode == 1 && !it.touch.enabled })
    test("first local touch edit starts with phone options", p.followTouch(app,new,false) &&
        !appNow().touch.fast && !appNow().touch.enabled)
    p.update(app,p.forApp(app).following(Field.TOUCH,false).copy(touch = user))
    test("local touch filters survive a round trip through phone inheritance",
        p.followTouch(app,p.active(app),true) && !appNow().touch.enabled &&
        p.followTouch(app,p.active(app),false) && appNow().touch == user)
    test("editing touch alone preserves all other fields", appNow().let {
        it.touch == user && it.thermal == "eco" && it.gpu.maxHz == table.last() && it.kernelMode == 1 })
    p.choose(phone,"plus")
    test("manual fields track phone mode on reload", appNow().let {
        it.touch == user && it.thermal == "game" && it.gpu.minHz == table[1] && it.kernelMode == 3 })
    p.update(app, p.forApp(app).following(Field.MAX,false).copy(gpu = GpuRange(maxHz = table[2])))
    test("lower cap pauses inherited floor without erasing it", appNow().gpu == GpuRange(maxHz = table[2]))
    p.update(app,p.forApp(app).following(Field.MAX,true))
    test("floor returns as soon as compatible", appNow().gpu == GpuRange(minHz = table[1]))
    p.update(app,p.forApp(app).following(Field.THERMAL,false).copy(thermal="auto"))
    test("app detection can be requested independently", appNow().thermal=="auto" && appNow().gpu.minHz==table[1])
    p.update(clone, AppProfile(gpu = GpuRange(maxHz = table[0]), kernelMode = 2))
    test("copy inherits dynamically and leaves dormant values at destination",
        p.copyProfile(app, clone) && p.active(clone).resolve(table,true) == appNow() &&
        p.forApp(clone).gpu.maxHz == table[0] && p.forApp(clone).kernelMode == 2)
    p.choose(phone,"balanced")
    test("copy follows later phone edits", p.active(clone).resolve(table,true).gpu.automatic)
    p.choose(phone,"custom")
    val captured=p.selected(phone)
    p.choose(phone,"auto")
    test("U1 stale editor cannot match after tile change", !p.matches(phone,captured))
    p.addCustom(app)
    p.unpin(app)
    test("U2 U5 own profiles stay visible after unpinning and game category change",
        p.visible(app,false) && app !in p.customPackages && p.mode(app)=="custom")
    p.reset(app)
    test("automatic games stay visible, ordinary apps can leave the list",
        p.visible(app,true) && !p.visible(app,false))
    p.update(app,AppProfile(touch=user.copy(preset=2)))
    p.update(clone,AppProfile(touch=user.copy(values=defaults)))
    test("U4 copying with no hardware preset copies the active fallbacks",
        p.copyProfile(app,clone,false) && p.forApp(clone).touch == p.forApp(app).touch)
    val old=Context()
    old.data.data.putAll(mapOf("mode_$app" to "custom","zen_$app" to "custom","profile_$app" to "auto"))
    val upgraded=GamePrefs(old)
    upgraded.choose(phone,"eco")
    upgraded.choose(app,"custom")
    test("upgrading a saved manual profile preserves intentional System and automatic",
        upgraded.active(app).resolve(table,true).let { it.thermal=="auto" && it.gpu.automatic })
    p.reset(app)
    p.choose(phone, "eco")
    p.choose(app, "performance")
    p.update(app, p.forApp(app).copy(touch = user))
    p.choose(app, "custom")
    test("changing touch in a preset before first Manual keeps Eco and the touch edit",
        appNow().let { it.thermal == "eco" && it.gpu.maxHz == table.last() && it.touch == user })
    for (mask in 0..Field.all) {
        val remote = AppProfile("game", user, GpuRange(table[1], table[0]), 3)
        val local = AppProfile("video", TouchOptions(), GpuRange(0, table[1]), 2, inherited = mask)
        p.update(phone,remote)
        p.update(app,local)
        val result=appNow()
        test("manual field mask $mask resolves independently after reload",
            result.thermal == (if (local.follows(Field.THERMAL)) "game" else "video") &&
            result.kernelMode == (if (local.follows(Field.KERNEL)) 3 else 2) &&
            result.touch.enabled == local.follows(Field.TOUCH) &&
            result.gpu.minHz == (if (local.follows(Field.MIN)) table[1] else 0) &&
            result.gpu.maxHz == (if (local.follows(Field.MAX)) table[0] else table[1]))
    }
}

private fun plusConsent() {
    val ctx = Context()
    val p = GamePrefs(ctx)
    val game = "test.game"
    val other = "test.other"
    val manual = AppProfile("game", user, GpuRange(500_000_000, 950_000_000), 3)
    for (owner in listOf(phone, game)) {
        p.update(owner, manual)
        p.choose(owner, "plus")
        test("existing Plus on $owner retains its original scenario without consent",
            !p.plusConfirmed(owner) && p.active(owner).resolve(emptyList(), true).thermal == "game")
        p.confirmPlus(owner)
        val reload = GamePrefs(ctx)
        test("Plus consent survives reload only on the chosen owner $owner",
            reload.plusConfirmed(owner) && reload.mode(owner) == "plus" &&
                !reload.plusConfirmed(other) && reload.forApp(owner).copy(zen = "custom") == manual)
        val tweaked = reload.forApp(owner).copy(touch = user.copy(enabled = false))
        reload.update(owner, tweaked)
        test("touch changes preserve Plus consent on $owner", GamePrefs(ctx).plusConfirmed(owner))
        if (owner == game) {
            val before = ctx.data.data.toMap()
            test("copy does not authorize another app",
                !p.copyProfile(game, other) && before == ctx.data.data)
        }
        p.choose(owner, "custom")
        test("manual controls survive changing Plus on $owner",
            !p.plusConfirmed(owner) && p.active(owner) == tweaked.copy(zen = "custom"))
        p.confirmPlus(owner)
        p.reset(owner)
        test("explicit reset clears Plus consent on $owner", !p.plusConfirmed(owner))
    }
    p.confirmPlus(phone)
    p.choose(game, "custom")
    test("partial inheritance never selects thermal scenario 6",
        p.owner(game) == game && !p.plusConfirmed(game) &&
            p.active(game).resolve(listOf(950000000, 736000000, 255000000), true).let {
                it.thermal == "normal" && it.kernelMode == 2 && it.gpu.automatic
            })
    p.confirmPlus(game)
    p.choose(game, GamePrefs.INHERIT)
    test("app follows the phone without retaining a separate Plus authorization",
        !p.plusConfirmed(game) && p.owner(game) == phone && p.plusConfirmed(phone))
}

fun main() {
    plusConsent()
    manualFields()
    policy()
    prefs()
    legacyProfiles()
    phoneAndAppModes()
    copyProfiles()
    session()
    println(checks.toString()+" checks, "+failures.size+" failed")
    check(failures.isEmpty()){failures}
}
