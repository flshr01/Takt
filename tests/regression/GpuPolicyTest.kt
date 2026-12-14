/*
 * SPDX-License-Identifier: Apache-2.0
 * JVM tests for the peridot performance controls. Run with tests/regression/run.sh.
 */
package com.grewal.notgamemode

import android.util.BoostFramework as Broker

private const val MIN_LEVEL = 0x42804000
private const val MAX_LEVEL = 0x42808000
private const val MHZ = 1_000_000
private const val A = "test.game.a"
private const val B = "test.game.b"

// qcom,gpu-pwrlevels by DTB msm-id. The driver can expose fewer bins.
private val clocks614 = listOf(1100, 1000, 950, 900, 835, 736, 684, 633, 500, 353, 255).map { it * MHZ }
private val clocks632 = clocks614.drop(2)
private val range = GpuRange(500 * MHZ, 835 * MHZ)
private val floorOnly = range.copy(maxHz = 0)
private val ceilingOnly = range.copy(minHz = 0)
private val baseline = GpuState(clocks614, 10, 0)
private val applied = GpuState(clocks614, 8, 4)

private var checks = 0
private fun expect(label: String, ok: Boolean) {
    check(ok) { label }
    checks++
    println("ok $label")
}

/** No timers, Android, driver files, or performance framework calls. */
private class FakeGpu : GpuDriver {
    var state: GpuState? = baseline
    var accepted = true
    var reads = 0
    var releases = 0
    val requests = mutableListOf<List<Int>>()
    val events = mutableListOf<String>()
    val session = GpuSession(this)

    override fun read(): GpuState? {
        reads++
        return state
    }

    override fun acquire(ms: Int, values: IntArray): Boolean {
        check(ms == 6500)
        events += "acquire"
        requests += values.toList()
        return accepted
    }

    override fun release() {
        releases++
        events += "release"
    }

    fun tick(at: Long, pkg: String? = A, gpu: GpuRange = range, cool: Boolean = true) =
        session.update(pkg, gpu, at, cool)
}

private fun tables() {
    for ((id, levels) in listOf(614 to clocks614, 632 to clocks632)) {
        val raw = "  " + levels.joinToString("  \t") + "\n"
        val state = GpuState.parse(raw, " ${levels.lastIndex}\n", "0\n")
        expect("$id preserves hardware order and parses whitespace",
            state == GpuState(levels, levels.lastIndex, 0))
        val low = if (id == 614) 8 else 6
        val high = if (id == 614) 4 else 2
        expect("$id encodes independent bounds in inverted level order",
            range.requests(levels).toList() == listOf(MIN_LEVEL, low, MAX_LEVEL, high))
        expect("$id emits only selected limits",
            floorOnly.requests(levels).toList() == listOf(MIN_LEVEL, low) &&
                ceilingOnly.requests(levels).toList() == listOf(MAX_LEVEL, high) &&
                GpuRange().requests(levels).isEmpty())
        val top = levels.first()
        expect("$id level zero is a real bound", GpuRange(top, top).requests(levels)
            .toList() == listOf(MIN_LEVEL, 0, MAX_LEVEL, 0))
        expect("$id equal valid bounds accept matching readback",
            GpuState(levels, low, low).accepts(GpuRange(range.minHz, range.minHz)))
        val candidates = levels + 0
        expect("$id all ${candidates.size * candidates.size} floor and ceiling pairs",
            candidates.all { f -> candidates.all { c ->
                val value = GpuRange(f, c)
                val valid = c == 0 || f <= c
                val encoded = runCatching { value.requests(levels).toList() }
                val expected = buildList {
                    if (f != 0) addAll(listOf(MIN_LEVEL, levels.indexOf(f)))
                    if (c != 0) addAll(listOf(MAX_LEVEL, levels.indexOf(c)))
                }
                value.valid(levels) == valid && if (valid) encoded.getOrNull() == expected
                else encoded.exceptionOrNull() is IllegalArgumentException
            } })
    }
    expect("different top speed after OTA is never silently remapped",
        !GpuRange(0, clocks614.first()).valid(clocks632))
    expect("negative, unsupported and inverted intervals are rejected",
        listOf(GpuRange(-1), GpuRange(0, -2), GpuRange(614 * MHZ), GpuRange(range.maxHz, range.minHz))
            .all { !it.valid(clocks614) && runCatching { it.requests(clocks614) }.isFailure })
    val tooMany = (65 downTo 1).joinToString(" ") { (it * MHZ).toString() }
    val malformed = listOf("", "x", "900000000", "0 0", "900000000 950000000",
        "950000000 950000000", "3000000000 500000000", "950000000 1", tooMany)
    expect("malformed, duplicate, ascending, oversized and out-of-range tables ignored",
        malformed.all { GpuState.parse(it, "1", "0") == null })
    val raw = clocks632.joinToString(" ")
    expect("bad or inconsistent driver indices rejected",
        listOf("-1" to "0", "9" to "0", "3" to "4", "8" to "-1", "X" to "0", "0" to "")
            .all { (f, c) -> GpuState.parse(raw, f, c) == null })
    expect("readback verifies only requested bounds",
        GpuState(clocks614, 8, 1).accepts(floorOnly) &&
            GpuState(clocks614, 9, 4).accepts(ceilingOnly) &&
            !GpuState(clocks614, 9, 4).accepts(range))
}

private fun leases() {
    val d = FakeGpu()
    expect("no foreground or automatic profiles skip driver access",
        d.tick(0, null) == GpuResult.SYSTEM && d.tick(1, gpu = GpuRange()) == GpuResult.SYSTEM &&
            d.requests.isEmpty() && d.reads == 0)
    expect("request starts unconfirmed", d.tick(100) == GpuResult.PENDING &&
        d.requests.single() == listOf(MIN_LEVEL, 8, MAX_LEVEL, 4))
    d.state = applied
    expect("no early confirmation", d.tick(799) == GpuResult.PENDING)
    expect("confirmed only after matching readback", d.tick(800) == GpuResult.CONFIRMED)
    expect("no early renewal", d.tick(3599) == GpuResult.CONFIRMED && d.requests.size == 1)
    expect("renewed lease keeps ownership", d.tick(3600) == GpuResult.CONFIRMED &&
        d.requests.size == 2 && d.releases == 0)
    expect("switching packages releases first even for identical ranges",
        d.tick(3700, B) == GpuResult.PENDING && d.events.takeLast(2) == listOf("release", "acquire"))
    expect("changing range releases before reacquisition",
        d.tick(3750, B, ceilingOnly) == GpuResult.PENDING &&
            d.events.takeLast(2) == listOf("release", "acquire") &&
            d.requests.last() == listOf(MAX_LEVEL, 4))
    expect("background releases once", d.tick(4000, null) == GpuResult.SYSTEM &&
        d.tick(5000, null) == GpuResult.SYSTEM && d.releases == 3)
    d.session.clear()
    expect("explicit cleanup is idempotent", d.releases == 3)
    d.tick(6000)
    expect("automatic setting releases active lease",
        d.tick(6100, gpu = GpuRange()) == GpuResult.SYSTEM && d.releases == 4)

    val expired = FakeGpu()
    expired.tick(0)
    expired.state = applied
    expired.tick(700)
    expect("expired lease reacquires without claiming prior confirmation",
        expired.tick(6500) == GpuResult.PENDING && expired.events == listOf("acquire", "release", "acquire"))
    val warm = FakeGpu()
    warm.tick(0)
    expect("thermal veto removes floor but keeps ceiling",
        warm.tick(50, cool = false) == GpuResult.PENDING && warm.releases == 1 &&
            warm.requests.last() == listOf(MAX_LEVEL, 4))
    warm.state = GpuState(clocks614, 10, 4)
    expect("warm device can confirm the ceiling independently",
        warm.tick(1000, cool = false) == GpuResult.CONFIRMED)
    expect("cooldown reopens original range",
        warm.tick(1200) == GpuResult.PENDING && warm.requests.last() == range.requests(clocks614).toList())
    expect("floor-only request pauses and releases while hot",
        warm.tick(1300, gpu = floorOnly, cool = false) == GpuResult.PAUSED && warm.releases == 3)
    expect("paused floor never reissues until safe",
        warm.tick(1500, gpu = floorOnly, cool = false) == GpuResult.PAUSED && warm.requests.size == 3 &&
            warm.tick(2000, gpu = floorOnly) == GpuResult.PENDING && warm.requests.last() == listOf(MIN_LEVEL, 8))
}

private fun failures() {
    val missing = FakeGpu().apply { state = null }
    expect("missing nodes avoid performance requests", missing.tick(0) == GpuResult.UNAVAILABLE &&
        missing.requests.isEmpty() && missing.releases == 0)
    val delayed = FakeGpu()
    delayed.tick(0)
    delayed.tick(4000)
    expect("expired unconfirmed lock does not restart the grace period",
        delayed.tick(6700) == GpuResult.CONFLICT && delayed.requests.size == 1 &&
            delayed.releases == 1 && delayed.tick(13_500) == GpuResult.CONFLICT)
    val stale = FakeGpu()
    expect("an unknown floor cannot be hidden by the thermal veto",
        stale.tick(1, gpu = GpuRange(100 * MHZ, 835 * MHZ), cool = false) ==
            GpuResult.UNAVAILABLE && stale.requests.isEmpty())
    val invalid = FakeGpu()
    expect("malformed profile never reaches broker",
        invalid.tick(10, gpu = GpuRange(990 * MHZ, 700 * MHZ)) == GpuResult.UNAVAILABLE && invalid.requests.isEmpty())
    val rejected = FakeGpu().apply { accepted = false }
    expect("denied broker leaves no owned handle", rejected.tick(0) == GpuResult.REJECTED &&
        rejected.releases == 0)
    rejected.accepted = true
    expect("denial is not retried in a loop", rejected.tick(20000) == GpuResult.REJECTED &&
        rejected.requests.size == 1)
    expect("new owner can retry", rejected.tick(21000, B) == GpuResult.PENDING)
    rejected.state = applied
    rejected.accepted = false
    expect("failed renewal clears held lease", rejected.tick(25000, B) == GpuResult.REJECTED &&
        rejected.releases == 1)
    val vanished = FakeGpu()
    vanished.tick(100)
    vanished.state = null
    expect("readback I/O failure releases", vanished.tick(300) == GpuResult.UNAVAILABLE &&
        vanished.releases == 1)
    val changed = FakeGpu()
    changed.tick(0)
    changed.state = GpuState(clocks632, 6, 2)
    expect("mid-session change of hardware table cancels the active lease",
        changed.tick(600) == GpuResult.UNAVAILABLE && changed.releases == 1)
    val busy = FakeGpu()
    busy.tick(0)
    expect("overlapping hint gets a grace period without renewal",
        busy.tick(4000) == GpuResult.PENDING && busy.requests.size == 1)
    expect("readback conflict stops at grace deadline", busy.tick(5500) == GpuResult.CONFLICT &&
        busy.releases == 1)
    expect("conflicting hint is not fought", busy.tick(8000) == GpuResult.CONFLICT &&
        busy.releases == 1 && busy.requests.size == 1)
    val changedOwner = FakeGpu()
    changedOwner.tick(0)
    changedOwner.state = applied
    changedOwner.tick(700)
    changedOwner.state = baseline
    expect("changed external limit after confirmation releases immediately",
        changedOwner.tick(701) == GpuResult.CONFLICT && changedOwner.releases == 1)
}

private class Kernel : KernelNode {
    var value: Int? = 2
    var denied = false
    val calls = mutableListOf<Int>()
    override fun read(): Int? = value
    override fun write(mode: Int): Boolean {
        calls += mode
        if (!denied) value = mode
        return !denied
    }
}

private fun kernelAndZen() {
    val context = android.content.Context()
    val prefs = GamePrefs(context)
    val initial = prefs.forApp(A).copy(gpu = range, kernelMode = 2, thermal = "navigation",
        touch = prefs.forApp(A).touch.copy(enabled = true))
    for (levels in listOf(clocks614, clocks632)) {
        for (zen in ZenProfiles.choices) {
            prefs.update(A, initial.copy(zen = zen))
            val saved = prefs.forApp(A)
            val current = ZenProfiles.resolve(saved, levels, false)
            val withKernel = ZenProfiles.resolve(saved, levels, true)
            expect("Zen $zen on ${levels.size} levels chooses only valid clock bounds",
                current.gpu.valid(levels) && current.gpu == withKernel.gpu &&
                    current.kernelMode == (if (zen == "custom") 2 else 0))
            val expected = when (zen) {
                "eco" -> current.thermal == "eco" && current.gpu.maxHz > 0 &&
                    !current.touch.fast && withKernel.kernelMode == 1
                "balanced" -> current.thermal == "normal" && current.gpu.automatic &&
                    !current.touch.fast && withKernel.kernelMode == 2
                "performance" -> current.thermal == "game" && current.gpu.automatic &&
                    current.touch.fast && withKernel.kernelMode == 3
                "plus" -> current.thermal == "game" && current.gpu.minHz > 0 &&
                    current.touch.fast && withKernel.kernelMode == 3
                else -> current == initial
            }
            expect("Zen $zen resolves without destroying the custom profile",
                expected && prefs.forApp(A).copy(zen = "custom") == initial)
        }
    }
    prefs.copyProfile(A, B)
    prefs.reset(A)
    expect("copy and reset isolate the listed app", prefs.forApp(B).gpu == range &&
        prefs.forApp(A).gpu.automatic && prefs.forApp(A).kernelMode == 0 &&
        prefs.forApp(A).zen == "custom")
    val before = context.data.applies
    val results = listOf(initial.copy(kernelMode = 4), initial.copy(zen = "unknown"),
        initial.copy(gpu = GpuRange(950 * MHZ, 500 * MHZ)))
    expect("reject invalid KP, Zen or inverted bounds atomically",
        results.all { runCatching { prefs.update(B, it) }.isFailure } &&
            context.data.applies == before)
    val driver = Kernel()
    val session = KernelSession(driver)
    driver.value = null
    session.update(A, 3)
    expect("missing KProfile never creates a write", driver.calls.isEmpty())
    driver.value = 2
    session.update(A, 3)
    repeat(20) { session.update(A, 3) }
    expect("kernel mode enabled once", driver.calls == listOf(3))
    session.update(B, 1)
    expect("switching apps restores the previous mode first", driver.calls == listOf(3,2,1))
    driver.denied = true
    expect("failed restoration retained", !session.clear())
    driver.denied = false
    expect("next retry restores the original kernel state", session.clear() && driver.value == 2)
    session.update(A, 3)
    driver.value = 1
    session.update(A, 3)
    expect("kernel settings changed elsewhere are respected", session.clear() && driver.value == 1)
    driver.denied = true
    val count = driver.calls.size
    repeat(10) { session.update(A, 3) }
    expect("denied KP writes are not repeated", driver.calls.size == count + 1)
}

private fun bridge() {
    val context = android.content.Context()
    val driver = QualcommGpu(context)
    val request = range.requests(clocks614)
    expect("framework reflective call and Android array signature", driver.acquire(6500, request)
        && Broker.last == (6500 to listOf(MIN_LEVEL, 8, MAX_LEVEL, 4)))
    expect("renew on the same Qualcomm instance", driver.acquire(6500, request) && Broker.creations == 1)
    driver.release()
    driver.release()
    expect("one release per owned instance", Broker.releases == 1)
    Broker.response = -1
    expect("failed acquisition discards the instance", !driver.acquire(6500, request) &&
        Broker.creations == 2 && Broker.releases == 2)
    Broker.response = 0
    expect("zero handle means failure, zero GPU index remains valid", !driver.acquire(6500, request))
    expect("normal thermal status permits a profile floor", QualcommGpu.canBoost(context))
    context.power.currentThermalStatus = 1
    expect("light throttling blocks any raised floor", !QualcommGpu.canBoost(context))
    context.power.currentThermalStatus = 0
    context.power.isPowerSaveMode = true
    expect("power saver always wins", !QualcommGpu.canBoost(context))
}

private fun profileTransitions() {
    val context = android.content.Context()
    val prefs = GamePrefs(context)
    val driver = FakeGpu()
    val node = Kernel()
    val controller = PerformanceController(context, driver, node)
    val phone = GamePrefs.DEVICE
    val cap = listOf(MAX_LEVEL, 7)
    val plus = listOf(MIN_LEVEL, 5)
    fun visit(pkg: String?, now: Long): AppProfile {
        val owner = prefs.owner(pkg)
        return controller.update(prefs.selected(owner), owner, now)
    }
    prefs.choose(phone, "eco")
    prefs.choose(A, "plus")
    expect("phone eco requests a cap before an app is identified",
        visit(null, 0).thermal == "eco" && driver.requests.single() == cap && node.value == 1)
    driver.state = GpuState(clocks614, 10, 7)
    expect("launcher and an inherited app reuse the same phone request",
        visit("launcher", 800).thermal == "eco" && visit(B, 900).thermal == "eco" &&
            driver.requests.size == 1 && driver.releases == 0 &&
            PerformanceController.lastPhone?.result == GpuResult.CONFIRMED)
    driver.state = baseline
    expect("local performance plus replaces the phone cap with a floor",
        visit(A, 1_000).thermal == "game" && driver.requests.last() == plus &&
            driver.releases == 1 && node.value == 3)
    driver.state = GpuState(clocks614, 5, 0)
    visit(A, 2_000)
    expect("phone edits do not change an active game exception",
        run { prefs.choose(phone, "balanced"); visit(A, 2_200).thermal == "game" } &&
            driver.requests.size == 2 && driver.releases == 1)
    expect("exit selects the latest phone policy and releases the boost",
        visit(B, 2_300).thermal == "normal" && driver.releases == 2 && node.value == 2)
    prefs.choose(phone, "eco")
    driver.state = baseline
    visit(B, 2_500)
    expect("phone request does not overwrite the last game feedback",
        PerformanceController.lastApp?.let { it.pkg == A && it.result == GpuResult.CONFIRMED } == true &&
            PerformanceController.lastPhone?.requested?.maxHz == clocks614[7])
    expect("reopening a game reuses its chosen floor, independent of phone eco",
        visit(A, 2_800).thermal == "game" && driver.requests.last() == plus)
    prefs.choose(A, GamePrefs.INHERIT)
    expect("switching to inheritance reapplies eco immediately",
        visit(A, 3_000).thermal == "eco" && driver.requests.last() == cap && node.value == 1)
    prefs.choose(phone, "plus")
    prefs.choose(B, "eco")
    expect("app eco overrides performance plus on the phone",
        visit(B, 3_200).thermal == "eco" && driver.requests.last() == cap && node.value == 1)
    expect("leaving eco restores performance plus", visit(A, 3_400).thermal == "game" &&
        driver.requests.last() == plus && node.value == 3)
    val releases = driver.releases
    context.power.isPowerSaveMode = true
    visit(A, 3_500)
    expect("Android power saver withdraws a phone-wide floor and kernel boost",
        driver.releases == releases + 1 && node.value == 2)
    context.power.isPowerSaveMode = false
    visit(A, 3_600)
    expect("screen lock clears phone-wide controls", controller.clear() &&
        driver.releases == releases + 2 && node.value == 2)
}

private fun manualGpuWithAutomaticThermal() {
    val context = android.content.Context()
    val prefs = GamePrefs(context)
    val driver = FakeGpu()
    val controller = PerformanceController(context, driver, Kernel())
    val phone = GamePrefs.DEVICE
    val cap = GpuRange(maxHz = clocks614[7])
    prefs.choose(phone, "custom")
    prefs.update(phone, prefs.forApp(phone).copy(gpu = cap))
    fun visit(pkg: String, time: Long, detected: Int): Int {
        val owner = prefs.owner(pkg)
        val profile = controller.update(prefs.selected(owner), owner, time)
        return ProfilePolicy.resolve(profile.thermal) { detected }
    }
    expect("manual GPU cap permits automatic game detection",
        visit(A, 0, ThermalProfile.GAME) == ThermalProfile.GAME &&
            driver.requests.single() == listOf(MAX_LEVEL, 7))
    driver.state = GpuState(clocks614, 10, 7)
    expect("thermal detection follows the foreground app without changing the phone cap",
        visit(B, 800, ThermalProfile.CAMERA) == ThermalProfile.CAMERA &&
            driver.requests.size == 1 && driver.releases == 0)
    prefs.choose(phone, "eco")
    prefs.choose(A, "custom")
    expect("new manual app profile inherits phone eco without replacing its cap",
        visit(A, 900, ThermalProfile.VIDEO) == ThermalProfile.ECO && driver.releases == 0 &&
            driver.requests.size == 1)
    prefs.update(A, prefs.forApp(A).following(Field.THERMAL, false).copy(thermal = "auto"))
    expect("explicit automatic thermal restores type detection while preserving the phone cap",
        visit(A, 1000, ThermalProfile.VIDEO) == ThermalProfile.VIDEO && driver.releases == 0 &&
            driver.requests.size == 1)
    prefs.update(A, prefs.forApp(A).following(Field.MAX, false).copy(gpu = GpuRange()))
    expect("explicit system ceiling opts out without changing automatic thermal",
        visit(A, 1100, ThermalProfile.VIDEO) == ThermalProfile.VIDEO && driver.releases == 1)
    prefs.choose(A, GamePrefs.INHERIT)
    prefs.choose(phone, "custom")
    expect("manual phone defaults survive changing presets and app inheritance",
        prefs.active(A).let { it.thermal == "auto" && it.gpu == cap && it.zen == "custom" })
    controller.clear()
}

private fun manualProfileLifetime() {
    val context = android.content.Context()
    val prefs = GamePrefs(context)
    val driver = FakeGpu()
    val controller = PerformanceController(context, driver, Kernel())
    prefs.update(A, AppProfile(gpu = range))
    val requested = range.requests(clocks614).toList()
    fun visit(pkg: String, at: Long) {
        val owner = prefs.owner(pkg)
        controller.update(prefs.selected(owner), owner, at)
    }
    visit(A, 0)
    expect("game receives exactly its saved manual limits", driver.requests.single() == requested)
    driver.state = applied
    for (at in 2_000L..602_000L step 2_000L) visit(A, at)
    expect("long sessions renew only the selected range without resetting the lease",
        driver.requests.size > 1 && driver.requests.all { it == requested } &&
            driver.releases == 0 && PerformanceController.lastApp?.result == GpuResult.CONFIRMED)
    context.power.currentThermalStatus = 1
    visit(A, 604_000)
    expect("heat removes only the selected floor and retains the user's ceiling",
        driver.requests.last() == ceilingOnly.requests(clocks614).toList() && driver.releases == 1)
    driver.state = GpuState(clocks614, 10, 4)
    visit(A, 606_000)
    expect("confirmed ceiling cannot hide the paused floor",
        PerformanceController.lastApp?.result == GpuResult.PAUSED && prefs.active(A).gpu == range)
    context.power.currentThermalStatus = 0
    visit(A, 608_000)
    expect("cooldown restores the original range", driver.requests.last() == requested)
    val count = driver.requests.size
    visit(B, 610_000)
    expect("leaving the game releases both limits for an automatic phone profile",
        driver.releases == 3 && driver.requests.size == count)
    driver.state = baseline
    visit(A, 612_000)
    expect("reopening the game reapplies exactly the saved limits",
        driver.requests.size == count + 1 && driver.requests.last() == requested)
    prefs.choose(A, "performance")
    visit(A, 614_000)
    expect("a system-managed GPU preset releases the limits without erasing them",
        driver.releases == 4 && driver.requests.size == count + 1 && prefs.forApp(A).gpu == range)
    prefs.choose(A, "custom")
    visit(A, 616_000)
    expect("manual selection restores the prior range after a preset",
        driver.requests.size == count + 2 && driver.requests.last() == requested)
    controller.clear()
}

private fun manualEditor() {
    expect("manual minimum lists system and frequencies up to the saved ceiling",
        range.choices(clocks614, true, false) == listOf(0, 255, 353, 500, 633, 684, 736, 835).map { it * MHZ })
    expect("manual maximum includes lower ceilings subject to confirmation",
        range.choices(clocks614, false, false) == listOf(0) + clocks614.reversed())
    expect("eco allows clearing a stored minimum and exposes every ceiling",
        range.choices(clocks614, true, true) == listOf(0) &&
            range.choices(clocks614, false, true) == listOf(0) + clocks614.reversed())
    expect("only lowering the ceiling past a stored minimum requires confirmation",
        range.conflictsWithMinimum(353 * MHZ) && !range.conflictsWithMinimum(500 * MHZ) &&
            !range.conflictsWithMinimum(0) && !range.conflictsWithMinimum(736 * MHZ))
    val unsupported = range.copy(minHz = 400 * MHZ)
    expect("unsupported saved clocks allow correction without resetting the profile",
        unsupported.choices(clocks614, true, false) == range.choices(clocks614, true, false) &&
            unsupported.choices(clocks614, false, true) == listOf(0) + clocks614.reversed())
    val profile = AppProfile(gpu = range)
    val feedback = PerformanceController.Feedback(A, GpuResult.CONFIRMED, range, "custom", "auto")
    expect("driver feedback belongs only to the same app and same current settings",
        feedback.matches(A, profile) && !feedback.matches(B, profile) &&
            !feedback.matches(A, profile.copy(gpu = GpuRange())) &&
            !feedback.matches(A, profile.copy(gpu = ceilingOnly)) &&
            !feedback.matches(A, profile.copy(thermal = "eco")) &&
            !feedback.matches(A, profile.copy(zen = "plus")))
}

fun main() {
    manualEditor()
    manualGpuWithAutomaticThermal()
    profileTransitions()
    bridge()
    kernelAndZen()
    tables()
    leases()
    failures()
    manualProfileLifetime()
    println("$checks GPU and profile checks passed")
}
