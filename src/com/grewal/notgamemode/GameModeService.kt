/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for Takt, 2026.
 */

package com.grewal.notgamemode

import android.app.KeyguardManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserManager
import android.service.quicksettings.TileService
import android.util.Log
import android.view.Display
import android.widget.Toast

enum class PlusStatus {
    ACTIVE, WAITING, FOCUS, COOLING, THERMAL, POWER, SAVER, LOW_BATTERY, HEALTH,
    PAUSED, UNAVAILABLE, RESET_FAILED
}

class GameModeService : Service() {
    private lateinit var prefs: GamePrefs
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private val foreground by lazy { ForegroundTracker(this) }
    private val display by lazy { getSystemService(DisplayManager::class.java)!! }
    private val users by lazy { getSystemService(UserManager::class.java)!! }
    private val power by lazy { getSystemService(PowerManager::class.java)!! }
    private val keyguard by lazy { getSystemService(KeyguardManager::class.java)!! }
    private val touches by lazy { createTouchSession(this) }
    private val performance by lazy { PerformanceController(this) }
    private val guard by lazy { DangerGuard(this) }
    private val temperatureChanged = PowerManager.OnThermalStatusChangedListener { status ->
        if (status != PowerManager.THERMAL_STATUS_NONE) danger.cancel()
        refresh()
    }
    private var resetWarning = false
    private var listening = false
    private var confirmedSince: Long? = null
    private var restoreAttempts = 0
    private val packagesChanged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            ThermalProfile.invalidatePackages()
            if (intent.action == Intent.ACTION_PACKAGE_REMOVED &&
                !intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
                val pkg = intent.data?.schemeSpecificPart
                if (pkg != null && pkg != GamePrefs.DEVICE && prefs.plusConfirmed(pkg)) {
                    prefs.choose(pkg, "plus")
                }
            }
            refresh()
        }
    }
    @Volatile private var stopping = false

    private val settingsChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        val last = lastAppPlus
        if (last != null && (key == null || key == GamePrefs.modeKey(last.first))) lastAppPlus = null
        refresh()
    }
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF ||
                intent.action == Intent.ACTION_POWER_CONNECTED ||
                intent.action == PowerManager.ACTION_POWER_SAVE_MODE_CHANGED) danger.cancel()
            refresh()
        }
    }

    // A saved Plus choice can request a fresh lease only for the confirmed foreground app.
    // Never keep a lease across apps, owners, or a switch back to a regular profile.
    private var window: Pair<String, String>? = null
    private data class Block(val window: Pair<String, String>, val external: Boolean = false)
    private var blocked: Block? = null

    private fun updateDanger(pkg: String?, owner: String?): PlusStatus? {
        val next = if (pkg != null && owner != null) pkg to owner else null
        if (pkg != null && next != blocked?.window) blocked = null
        if (pkg != null && pkg != pausedPackage) pausedPackage = null
        if (next == null && window == null && !danger.armed()) {
            return if (owner == null) null else PlusStatus.FOCUS
        }
        val now = SystemClock.elapsedRealtime()
        val wall = System.currentTimeMillis()
        fun updateLease(focus: String?, sample: DangerSample?): DangerResult {
            val result = danger.update(guard, focus, now, sample)
            // Do not replace another controller's scenario with our Balanced fallback.
            // A missing focus snapshot is not evidence of a different app.
            if (result == DangerResult.SUPERSEDED && (pkg == null || next == window)) {
                blocked = window?.let { Block(it, external = true) }
            }
            return result
        }
        val since = confirmedSince
        val interrupted = next != null && window == next && since != null &&
            foreground.switchedAway(next.first, since)
        if (window != next || interrupted || next == null || pkg == pausedPackage) {
            danger.cancel()
            if (danger.armed() && updateLease(null, null) == DangerResult.RESET_FAILED) {
                reportDanger(DangerResult.RESET_FAILED)
                return PlusStatus.RESET_FAILED
            }
            if (confirmedSince != null) reportDanger(DangerResult.STOPPED)
            confirmedSince = null
            window = next
            if (next == null || interrupted || pkg == pausedPackage) {
                guard.stopMonitoring()
                return when {
                    owner == null -> null
                    pkg == null || interrupted -> PlusStatus.FOCUS
                    else -> PlusStatus.PAUSED
                }
            }
        }
        if (!listening) return PlusStatus.UNAVAILABLE
        if (next == blocked?.window) {
            // A rollback may require multiple attempts. Never renew or request a
            // lease here while the independent recovery alarm is still armed.
            if (danger.armed()) reportDanger(updateLease(null, null))
            if (!danger.armed()) confirmedSince = null
            return if (danger.armed()) PlusStatus.RESET_FAILED else PlusStatus.PAUSED
        }
        val sample = guard.monitoredSample()
        fun inactive() = when {
            sample == null || sample.board == null -> PlusStatus.UNAVAILABLE
            !sample.healthy -> PlusStatus.HEALTH
            !sample.cool -> PlusStatus.THERMAL
            !sample.unplugged -> PlusStatus.POWER
            sample.isPowerSave -> PlusStatus.SAVER
            !sample.validCharge() -> PlusStatus.UNAVAILABLE
            !sample.enoughCharge() -> PlusStatus.LOW_BATTERY
            !sample.fresh -> PlusStatus.WAITING
            sample.board > DangerSample.START_LIMIT -> PlusStatus.COOLING
            else -> PlusStatus.WAITING
        }
        val result = if (danger.armed()) {
            updateLease(next.first, sample)
        } else {
            // Cold start, including after a reboot, always waits for a real sensor update.
            if (sample?.canStart() != true) return inactive()
            if (!foreground.historyAvailable()) return PlusStatus.FOCUS
            if (!prefs.plusConfirmed(next.second) || prefs.owner(next.first) != next.second)
                return PlusStatus.UNAVAILABLE
            confirmedSince = wall
            danger.start(guard, next.first, now, sample)
        }
        reportDanger(result)
        if (result == DangerResult.STARTED || result == DangerResult.ACTIVE) return PlusStatus.ACTIVE
        if (result == DangerResult.RESET_FAILED || !danger.mayRecheck) {
            // A failed alarm, lost ownership or a rejected write must not trigger a
            // write loop. Require another foreground window before trying again.
            if (blocked == null) blocked = Block(next)
            guard.stopMonitoring()
        } else if (danger.mayRecheck && sample?.permits() == true) {
            // A brief power transition may have ended before the worker observed it.
            // Revalidate the sensor instead of mistaking this for a failed lease.
            guard.stopMonitoring()
        }
        if (!danger.armed()) confirmedSince = null
        return when {
            result == DangerResult.RESET_FAILED -> PlusStatus.RESET_FAILED
            next == blocked?.window -> PlusStatus.PAUSED
            else -> inactive()
        }
    }

    private fun reportDanger(result: DangerResult) {
        if (result == DangerResult.ACTIVE || result == DangerResult.IDLE) return
        val warn = result == DangerResult.RESET_FAILED && !resetWarning
        resetWarning = result == DangerResult.RESET_FAILED
        if (warn) mainExecutor.execute {
            Toast.makeText(this, R.string.danger_reset_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun publishStatus(status: PlusStatus?) {
        if (plusState == status) return
        plusState = status
        mainExecutor.execute {
            runCatching {
                TileService.requestListeningState(this,
                    ComponentName(this, ThermalProfileTileService::class.java))
            }
        }
    }

    // Read the current supply on a transition, including after a process restart.
    // A full or bypassed battery may still have an external supply attached.
    private fun sleepEcoAllowed(): Boolean {
        if (!prefs.screenOffEco || !users.isUserUnlocked) return false
        if (!prefs.skipEcoOnPower) return true
        return runCatching {
            registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                ?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) == 0
        }.getOrDefault(false)
    }

    private fun restore(screenOffEco: Boolean = false): Boolean {
        danger.cancel()
        foreground.reset()
        // Every subsystem gets a chance to release its own settings after a partial failure.
        val session = runCatching {
            publishStatus(updateDanger(null, null))
            !danger.armed()
        }.getOrDefault(false)
        val normal = blocked?.external == true ||
            runCatching { ThermalProfile.apply(ThermalProfile.NORMAL) }.getOrDefault(false)
        val released = runCatching {
            performance.clear(SystemClock.elapsedRealtime(), screenOffEco)
        }.getOrDefault(false)
        val touch = runCatching { touches.restore() }.getOrDefault(false)
        return session && normal && released && touch
    }

    private val poll = object : Runnable {
        override fun run() {
            if (stopping) return
            var again = true
            try {
                val interactive = power.isInteractive
                val awake = interactive && users.isUserUnlocked && !keyguard.isKeyguardLocked
                if (!awake) {
                    preview?.confirmed = false
                    // A lit lock screen must release Eco without resuming the previous game.
                    again = !restore(screenOffEco = !interactive && sleepEcoAllowed())
                    restoreAttempts = if (again) (restoreAttempts + 1).coerceAtMost(6) else 0
                } else {
                    restoreAttempts = 0
                    val focus = foreground.current()
                    val pkg = focus.pkg
                    val owner = prefs.owner(pkg)
                    val saved = prefs.selected(owner)
                    val guarded = saved.zen == "plus" && prefs.plusConfirmed(owner)
                    val status = updateDanger(pkg?.takeIf { focus.confirmed }, owner.takeIf { guarded })
                    publishStatus(status)
                    if (owner != GamePrefs.DEVICE && guarded && status != null && focus.confirmed) {
                        lastAppPlus = owner to status
                    }
                    val active = status == PlusStatus.ACTIVE
                    // While the thermal lease is pending or suspended, release both the
                    // GPU floor and KP3, even if a previous thermal write still needs recovery.
                    val effective = if (!active && (guarded || danger.armed()))
                        saved.copy(zen = "balanced") else saved
                    val profile = performance.update(effective, owner)
                    if (!active && !danger.armed() && blocked?.external != true) {
                        val scenario = ProfilePolicy.resolve(profile.thermal) {
                            ThermalProfile.forPackage(this@GameModeService, pkg)
                        }
                        ThermalProfile.apply(scenario)
                    }
                    val rotation = display.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: 0
                    val pending = preview
                    if (pending != null) {
                        // A preview can be requested before the activity gets focus. Wait for
                        // the real window. Once started, reject any loss of focus or readback.
                        if (focus.confirmed && pkg == packageName) {
                            if (pending.accepted != false) {
                                pending.accepted = touches.preview(pending.options, rotation,
                                    pending.rateRequested, first = pending.accepted == null)
                            }
                        } else if (pending.accepted != null) {
                            pending.accepted = false
                        }
                        pending.confirmed = pending.accepted
                    }
                    if (pending?.accepted != true || pending !== preview) {
                        touches.update(profile.touch, rotation)
                    }
                }
            } catch (e: RuntimeException) {
                preview?.confirmed = false
                Log.e(TAG, "Cannot update app profile", e)
                restore()
            }
            if (again && !stopping && !handler.hasCallbacks(this)) {
                val delay = when {
                    danger.armed() -> 1000L
                    restoreAttempts > 0 -> 1000L shl (restoreAttempts - 1)
                    else -> POLL_MS
                }
                handler.postDelayed(this, delay)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread(TAG).apply { start() }
        handler = Handler(thread.looper)
        handler.post {
            // A restarted process has no permission to resume an old session.
            if (ThermalProfile.read() == ThermalProfile.NO_LIMITS) {
                ThermalProfile.apply(ThermalProfile.NORMAL)
            }
        }
        prefs = GamePrefs(this)
        prefs.observe(settingsChanged)
        listening = runCatching {
            power.addThermalStatusListener(temperatureChanged)
        }.isSuccess
        registerReceiver(packagesChanged, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }, RECEIVER_NOT_EXPORTED)
        registerReceiver(screen, IntentFilter().apply {
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_USER_UNLOCKED)
        }, RECEIVER_NOT_EXPORTED)
        refresh()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        refresh()
        return START_STICKY
    }

    private fun refresh() {
        if (stopping) return
        handler.removeCallbacks(poll)
        handler.post(poll)
    }

    override fun onDestroy() {
        stopping = true
        if (listening) runCatching { power.removeThermalStatusListener(temperatureChanged) }
        prefs.forget(settingsChanged)
        unregisterReceiver(packagesChanged)
        unregisterReceiver(screen)
        handler.removeCallbacks(poll)
        handler.post { restore() }
        thread.quitSafely()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "GameModeService"
        private const val POLL_MS = 2000L

        val danger = DangerSession()
        @Volatile var plusState: PlusStatus? = null
            private set
        // Only the last app observation, in memory. Opening Takt itself changes the foreground.
        @Volatile var lastAppPlus: Pair<String, PlusStatus>? = null
            private set
        @Volatile private var pausedPackage: String? = null

        fun stopDanger(context: Context) {
            pausedPackage = danger.targetPackage() ?: return
            danger.cancel()
            context.startService(Intent(context, GameModeService::class.java))
        }

        class Preview(val options: TouchOptions, val rateRequested: Boolean) {
            var accepted: Boolean? = null // worker thread only
            @Volatile var confirmed: Boolean? = null
        }
        @Volatile private var preview: Preview? = null

        /** The touch test never persists its changes or runs a different thermal scenario. */
        fun test(context: Context, options: TouchOptions?, hasRate: Boolean = true): Preview? {
            val request = options?.let { Preview(it, it.enabled && hasRate) }
            preview = request
            context.startService(Intent(context, GameModeService::class.java))
            return request
        }
    }
}
