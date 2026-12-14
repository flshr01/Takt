// SPDX-License-Identifier: Apache-2.0
package com.grewal.notgamemode

import android.content.Context
import android.util.BoostFramework as Broker

private val levels = listOf(1100, 1000, 950, 900, 835, 736, 684, 633, 500, 353, 255)
    .map { it * 1_000_000 }
private val idle = GpuState(levels, 10, 0)
private val cap = GpuRange(maxHz = levels[7])
private val plus = AppProfile(zen = "plus")
private val eco = AppProfile(zen = "eco")
private val manual = AppProfile(gpu = cap)
private const val app = "example.game"

private class MockDriver(val delegate: GpuDriver? = null) : GpuDriver {
    var state: GpuState? = idle
    var accept = true
    var reads = 0
    var acquires = 0
    var releases = 0
    override fun read(): GpuState? { reads++; return state }
    override fun acquire(ms: Int, values: IntArray): Boolean {
        acquires++
        return delegate?.acquire(ms, values) ?: accept
    }
    override fun release() { releases++; delegate?.release() }
}

private class MockKernel : KernelNode {
    var actual = 2
    var reject = false
    var failReadback = false
    var writes = mutableListOf<Int>()
    override fun read() = actual
    override fun write(mode: Int): Boolean {
        writes += mode
        if (reject) return false
        actual = mode
        // Simulate successful file write followed by failed or delayed readback.
        return !failReadback
    }
}

private fun gpuReadFailures() {
    val ctx = Context()
    val driver = MockDriver()
    val prefs = GamePrefs(ctx)
    prefs.update(GamePrefs.DEVICE, manual)
    val pc = PerformanceController(ctx, driver, MockKernel())
    fun poll(pkg: String, t: Long) = pc.update(prefs.active(pkg), prefs.owner(pkg), t)
    poll("home", 0)
    driver.state = idle.copy(ceiling = 7)
    poll("home", 2000)
    check(PerformanceController.lastPhone?.result == GpuResult.CONFIRMED)
    driver.state = null
    poll("home", 4000)
    check(PerformanceController.lastPhone?.result == GpuResult.UNAVAILABLE && driver.releases == 1)
    val reads = driver.reads
    driver.state = idle
    poll(app, 5999)
    check(driver.reads == reads)
    poll(app, 6000)
    check(PerformanceController.lastPhone?.result == GpuResult.PENDING && driver.acquires == 2)
    driver.state = idle.copy(ceiling = 7)
    repeat(299) { poll(if (it % 2 == 0) app else "home", 8000L + it * 2000) }
    check(PerformanceController.lastPhone?.result == GpuResult.CONFIRMED && driver.releases == 1)
    check(pc.clear() && PerformanceController.lastPhone == null)
    println("G1 transient read error recovered across inherited apps, confirmed for 300 polls")

    val missing = MockDriver().apply { state = null }
    val session = GpuSession(missing)
    repeat(300) { check(session.update(app, cap, 2000L * it, false) == GpuResult.UNAVAILABLE) }
    check(missing.reads in 5..30 && missing.acquires == 0)
    println("G1 repeated I/O failures backed off to ${missing.reads} reads over 300 polls")

    val suppressed = MockDriver().apply { state = null }
    val gpu = GpuSession(suppressed)
    check(gpu.update(app, cap.copy(minHz = levels[9]), 0, false) == GpuResult.UNAVAILABLE)
    suppressed.state = idle
    check(gpu.update(app, cap, 100, false) == GpuResult.PENDING && suppressed.acquires == 1)
    suppressed.state = idle.copy(ceiling = 7)
    check(gpu.update(app, cap.copy(minHz = levels[10]), 1000, false) == GpuResult.CONFIRMED)
    check(suppressed.releases == 0 && suppressed.acquires == 1)
    println("G2 changed paused floor unblocked retries without overwriting a valid cap")
}

private fun gpuPresets() {
    val driver = MockDriver()
    val pc = PerformanceController(Context(), driver, MockKernel())
    pc.update(eco, app, 0)
    driver.state = idle.copy(ceiling = 7)
    pc.update(eco, app, 2000)
    check(PerformanceController.lastApp?.result == GpuResult.CONFIRMED && driver.reads == 2)
    driver.state = null
    val resolved = pc.update(eco, app, 4000)
    val last = PerformanceController.lastApp!!
    check(resolved.gpu.automatic && driver.releases == 1 && last.result == GpuResult.UNAVAILABLE)
    check(!last.matches(app, eco.resolve(levels, true)))
    driver.state = idle
    pc.update(eco, app, 6000)
    check(PerformanceController.lastApp?.result == GpuResult.PENDING)
    pc.update(AppProfile(), app, 7000)
    check(PerformanceController.lastApp == null)
    println("G3 one snapshot per preset poll, no stale confirmations on table loss or reset")

    val denied = MockDriver().apply { accept = false }
    val other = PerformanceController(Context(), denied, MockKernel())
    repeat(20) {
        denied.state = if (it % 2 == 0) idle else null
        other.update(plus, app, it * 2000L)
    }
    check(denied.acquires == 1)
    denied.state = idle
    denied.accept = true
    other.update(eco, app, 40000)
    check(denied.acquires == 2)
    println("G4 one rejected acquisition in 20 alternating polls, a different request is allowed")

    val inherited = AppProfile(inherited = Field.all, phone = eco)
    val local = inherited.following(Field.TOUCH, false).copy(touch = TouchOptions(enabled = true))
    val kernel = MockKernel()
    val inheritedDriver = MockDriver()
    val manualController = PerformanceController(Context(), inheritedDriver, kernel)
    manualController.update(eco, GamePrefs.DEVICE, 0)
    inheritedDriver.state = idle.copy(ceiling = 7)
    val selected = manualController.update(local, app, 1000)
    check(selected.gpu == cap && selected.touch.enabled && selected.thermal == "eco" && kernel.actual == 1)
    manualController.update(eco, GamePrefs.DEVICE, 2000)
    check(inheritedDriver.acquires == 1 && inheritedDriver.releases == 0 && kernel.writes == listOf(1))
    check(manualController.clear() && kernel.actual == 2)
    println("Inherited phone policy and manual touch settings work together")
}

private fun gpuRelease() {
    for (failure in listOf(false, true)) {
        val ctx = Context()
        val driver = MockDriver(QualcommGpu(ctx))
        val node = MockKernel()
        val pc = PerformanceController(ctx, driver, node)
        Broker.now = 0
        Broker.throwOnRelease = failure
        Broker.releases = 0
        pc.update(plus, app, Broker.now)
        check(PerformanceController.lastApp?.result == GpuResult.PENDING)
        Broker.now = 500
        check(!pc.clear(Broker.now) && !pc.clear(Broker.now) && Broker.releases == 1)
        check(node.actual == 2 && Broker.heldUntil - Broker.now == 6000L)
        Broker.now = 3500
        pc.update(eco, "other.game", Broker.now)
        check(driver.acquires == 1 && PerformanceController.lastApp?.result == GpuResult.UNAVAILABLE)
        check(!pc.clear(Broker.now))
        Broker.now = 7000
        check(pc.clear(Broker.now) && Broker.releases == 1 && Broker.heldUntil <= Broker.now)
        pc.update(eco, app, Broker.now)
        check(driver.acquires == 2 && PerformanceController.lastApp?.result == GpuResult.PENDING)
        println("G5 failed release (${if (failure) "exception" else "-1"}) blocked overlapping requests, kernel restored")
    }
}

private fun lostHandle() {
    val ctx = Context()
    val driver = MockDriver(QualcommGpu(ctx))
    val pc = PerformanceController(ctx, driver, MockKernel())
    Broker.now = 0
    Broker.releases = 0
    Broker.throwOnRelease = false
    Broker.releaseStatus = 0
    pc.update(plus, app, Broker.now)
    driver.state = idle.copy(floor = 5)
    Broker.now = 4000
    Broker.denyAcquire = true
    pc.update(plus, app, Broker.now)
    check(Broker.releases == 1 && !pc.clear(Broker.now) && Broker.heldUntil == 6500L)
    Broker.denyAcquire = false
    pc.update(eco, "other.game", 5000)
    check(driver.acquires == 2 && PerformanceController.lastApp?.result == GpuResult.UNAVAILABLE)
    check(pc.clear(10500))
    println("G5 a failed renewal cannot release the previous handle even if the broker returns success")
}

private fun kernelFailures() {
    val partial = MockKernel().apply { failReadback = true }
    val kp = KernelSession(partial)
    kp.update(app, 3)
    check(kp.clear() && partial.actual == 2 && partial.writes == listOf(3, 2))
    println("K1 partial write restored after failed readback")
    val denied = MockKernel().apply { reject = true }
    val kp2 = KernelSession(denied)
    repeat(10) { kp2.update(app, 3) }
    denied.reject = false
    repeat(10) { kp2.update(app, 1) }
    check(denied.actual == 1 && denied.writes == listOf(3, 1))
    println("K2 denied request suppressed until same owner changes mode")
    val sleep = MockKernel()
    val pc = PerformanceController(Context(), MockDriver(), sleep)
    pc.update(plus, app, 0)
    sleep.reject = true
    check(!pc.clear() && sleep.actual == 3)
    sleep.reject = false
    check(pc.clear() && sleep.actual == 2)
    println("K3 rollback failure reported, retry restored baseline")
    val file = java.io.File(System.getProperty("java.io.tmpdir"), "kprofile-test")
    val process = MockKernel()
    var boot = 1
    fun session() = KernelSession(process, KernelJournal(file) { boot })
    session().update(app, 3)
    check(file.isFile && process.actual == 3)
    check(session().clear() && process.actual == 2 && !file.exists())
    session().update(app, 3)
    process.actual = 1
    check(session().clear() && process.actual == 1 && !file.exists())
    session().update(app, 3)
    boot++
    check(session().clear() && process.actual == 3)
    boot = -1
    session().update(app, 1)
    check(process.actual == 3)
    println("K4 process restart restored owned kernel mode, respected external write and new boot")
}

private fun kernelSystemMode() {
    val tmp = java.io.File(checkNotNull(System.getProperty("java.io.tmpdir")))
    val target = java.io.File(tmp, "kp_mode")
    val journal = java.io.File(tmp, "kp-recovery")
    val node = KProfileNode(target)
    fun session() = KernelSession(node, KernelJournal(journal) { 5 })
    check(node.read() == null && !node.write(1) && !target.exists())
    for (invalid in listOf("", "4", "-1", "unknown")) {
        target.writeText(invalid)
        check(node.read() == null && !node.write(2))
    }
    target.writeText("0\n")
    check(node.read() == 0 && !node.write(-1) && !node.write(4))
    for (mode in 1..3) {
        val active = session()
        active.update(app, mode)
        check(node.read() == mode && journal.readText() == "5 0 $mode")
        check(session().clear() && node.read() == 0 && !journal.exists())
    }
    val active = session()
    active.update("phone", 1)
    active.update(app, 3)
    check(node.read() == 3)
    active.update("phone", 1)
    check(node.read() == 1)
    active.update("phone", 0)
    check(node.read() == 0 && !journal.exists())
    active.update(app, 1)
    target.writeText("2")
    check(active.clear() && node.read() == 2)
    println("K5 system baseline, app switching, external writes, restart and invalid ABI")
}

private fun sleepProfiles() {
    // Start from a game, keep the CPU policy idle without ever renewing a graphics lease.
    val gfx = MockDriver()
    val cpu = MockKernel().apply { actual = 0 }
    val pc = PerformanceController(Context(), gfx, cpu)
    pc.update(plus, app, 0)
    check(cpu.actual == 3 && gfx.acquires == 1)
    cpu.reject = true
    check(!pc.clear(50, true) && cpu.actual == 3 && gfx.releases == 1)
    cpu.reject = false
    check(pc.clear(1050, true) && cpu.actual == 1)
    val writes = cpu.writes.toList()
    repeat(100) { check(pc.clear(1100L + it, true)) }
    check(cpu.writes == writes && gfx.acquires == 1 && gfx.releases == 1)
    check(PerformanceController.last == null && PerformanceController.lastApp == null)
    check(pc.clear(10000) && cpu.actual == 0)
    println("S1 pending KP3 rollback retries, then one Eco write, no graphics lease or repeated writes")

    val preexisting = MockKernel().apply { actual = 1 }
    val noOwner = KernelSession(preexisting)
    check(noOwner.screenOff() && preexisting.writes.isEmpty())
    preexisting.actual = 2
    check(noOwner.screenOff() && noOwner.clear() && preexisting.writes.isEmpty())
    val outside = MockKernel()
    val session = KernelSession(outside)
    session.update(app, 3)
    outside.actual = 0
    repeat(3) { check(session.screenOff()) }
    check(session.clear() && outside.actual == 0 && outside.writes == listOf(3))
    check(session.screenOff() && outside.actual == 1)
    outside.actual = 2
    repeat(3) { check(session.screenOff()) }
    check(session.clear() && outside.actual == 2 && outside.writes == listOf(3, 1))
    println("S2 no claim of existing Eco, external writes respected before and during screen-off")

    val path = java.io.File(System.getProperty("java.io.tmpdir"), "sleep-kp")
    var boot = 8
    val process = MockKernel().apply { actual = 0 }
    fun restart() = KernelSession(process, KernelJournal(path) { boot })
    restart().update(app, 1)
    val sleeping = restart()
    check(sleeping.screenOff() && process.writes == listOf(1) && path.readText() == "8 0 1")
    check(restart().screenOff() && process.writes == listOf(1))
    check(restart().clear() && process.actual == 0 && !path.exists())
    check(restart().screenOff())
    process.actual = 3
    check(restart().screenOff() && process.actual == 3 && !path.exists())
    check(restart().screenOff() && process.actual == 1)
    boot++
    process.actual = 2
    check(restart().clear() && process.actual == 2)
    println("S3 preserved Eco journal on restart, external ownership and new boot respected")

    val denied = MockKernel().apply { reject = true }
    val skipped = KernelSession(denied)
    repeat(20) { check(skipped.screenOff()) }
    check(skipped.clear() && denied.actual == 2 && denied.writes == listOf(1))
    val partial = MockKernel().apply { failReadback = true }
    val partialSession = KernelSession(partial)
    check(partialSession.screenOff() && partial.actual == 2 && partial.writes == listOf(1, 2))
    val missing = KernelSession(object : KernelNode {
        override fun read(): Int? = null
        override fun write(mode: Int): Boolean = error("unavailable driver")
    })
    check(missing.screenOff() && missing.clear())
    println("S4 denied, partially applied and unsupported Eco requests leave no outstanding work")

    // Undo sleep before asking for a newly selected foreground profile.
    for (baseline in 0..3) {
        for (preset in listOf("eco", "balanced", "performance", "plus", "custom")) {
            val node = MockKernel().apply { actual = baseline }
            val controller = PerformanceController(Context(), MockDriver(), node)
            controller.update(AppProfile(zen = preset), app, 0)
            check(controller.clear(200L, true) && node.actual == 1)
            controller.update(AppProfile(zen = "balanced"), "reader", 400)
            check(node.actual == 2)
            check(controller.clear(500) && node.actual == baseline)
        }
    }
    println("S5 20 baseline/preset combinations restored after waking into a different app")
}

private fun respectPreexistingKernelMode() {
    val node = MockKernel().apply { actual = 3 }
    val session = KernelSession(node)
    session.update(app, 3)
    check(node.writes.isEmpty())
    node.actual = 1
    repeat(2) { session.update(app, 3) }
    check(node.actual == 1 && node.writes.isEmpty()) {
        "External KProfile 1 replaced by ${node.actual}, writes=${node.writes}"
    }
    session.update("reader", 2)
    check(node.actual == 2 && node.writes == listOf(2))
    session.update(app, 3)
    check(node.actual == 3 && node.writes == listOf(2, 1, 3))
    check(session.clear() && node.actual == 1)

    // If the first observation of the takeover coincides with sleep, do not
    // replace the new policy. A subsequent wake can choose a new profile.
    session.update(app, 1)
    node.actual = 2
    check(session.screenOff() && node.actual == 2)
    check(session.clear() && node.actual == 2)
    session.update(app, 3)
    check(node.actual == 3 && session.clear() && node.actual == 2)
    println("K6 preexisting KProfile, external takeover, sleep and reentry")
}

fun main() {
    respectPreexistingKernelMode()
    gpuReadFailures()
    gpuPresets()
    gpuRelease()
    lostHandle()
    kernelFailures()
    kernelSystemMode()
    sleepProfiles()
    println("GPU and KProfile recovery checks passed on JVM stubs")
}
