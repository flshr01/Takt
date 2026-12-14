/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for Takt, 2026.
 */

package com.grewal.notgamemode

import android.app.AlertDialog
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.BatteryManager
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import android.widget.ScrollView
import java.text.Collator
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask

class GameModeActivity : ProfileActivity() {
    private data class Entry(val pkg: String, val name: String, val icon: Drawable?, val game: Boolean)
    private val loader = Executors.newSingleThreadExecutor()
    private var apps: List<Entry>? = null
    private var picker: AlertDialog? = null
    @Volatile private var generation = 0
    private val changed = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (GamePrefs.phoneChanged(key)) render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startService(Intent(this, GameModeService::class.java))
    }

    override fun onResume() {
        super.onResume()
        prefs.observe(changed)
        render()
        val id = ++generation
        val pinned = prefs.customPackages
        loader.execute {
            val pm = packageManager
            val collator = Collator.getInstance(java.util.Locale.ENGLISH)
            val loaded = pm.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
            ).map { it.activityInfo.applicationInfo }
                .distinctBy { it.packageName }
                .filter { it.packageName != packageName }
                .mapNotNull { info ->
                    runCatching {
                        if (generation != id || Thread.currentThread().isInterrupted) return@execute
                        val game = ThermalProfile.forPackage(this, info.packageName) == ThermalProfile.GAME
                        val icon = if (prefs.visible(info.packageName, game, pinned)) info.loadIcon(pm) else null
                        Entry(info.packageName, info.loadLabel(pm).toString(), icon, game)
                    }.getOrNull()
                }.sortedWith { a, b -> collator.compare(a.name, b.name) }
            runOnUiThread {
                if (!isDestroyed && !isFinishing && generation == id) {
                    apps = loaded
                    render()
                }
            }
        }
    }

    override fun onPause() {
        generation++
        prefs.forget(changed)
        super.onPause()
    }

    override fun onDestroy() {
        picker?.dismiss()
        loader.shutdownNow()
        super.onDestroy()
    }

    private fun render(): Unit = rebuild {
        header(getText(R.string.app_name))
        val phone = GamePrefs.DEVICE
        val phoneLabel = selectedLabel(phone)
        phoneCard(phoneLabel) { openApp(phone) }
        hint(getText(R.string.phone_hint))
        if (ThermalProfile.failed) hint(getText(R.string.thermal_failed))
        if (KProfile.read() != null) {
            val enabled = prefs.screenOffEco
            card(18).apply {
                toggle(R.string.screen_off_eco, enabled, R.drawable.gp_sleep) {
                    prefs.screenOffEco = it
                }
                if (enabled) {
                    toggle(R.string.skip_eco_on_power, prefs.skipEcoOnPower) {
                        prefs.skipEcoOnPower = it
                    }
                }
            }
            if (enabled) hint(getText(R.string.screen_off_eco_hint))
        }
        section(R.string.apps)
        val list = card()
        val current = apps
        if (current == null) {
            list.row(getText(R.string.loading))
        } else {
            val pinned = prefs.customPackages
            val (shown, available) = current.partition { prefs.visible(it.pkg, it.game, pinned) }
            for (app in shown.sortedByDescending { it.pkg in pinned }) {
                val choice = prefs.mode(app.pkg)
                val label = if (choice == GamePrefs.INHERIT) {
                    getString(R.string.device_default_label, phoneLabel)
                } else selectedLabel(app.pkg)
                val localTouch = choice != GamePrefs.INHERIT && prefs.selected(app.pkg).let {
                    !it.follows(Field.TOUCH) && it.touch.enabled
                }
                val detail = if (localTouch) getString(R.string.touch_badge, label) else label
                list.row(app.name, icon = app.icon, caption = detail) { openApp(app.pkg) }
            }
            if (available.isNotEmpty()) {
                list.row(getText(R.string.add), icon = getDrawable(R.drawable.gp_plus),
                    color = R.color.accent, chevron = false) {
                    pick(available)
                }
            }
            if (shown.isEmpty()) hint(getText(if (available.isEmpty()) R.string.empty else R.string.none))
        }
        section(R.string.tools)
        card().apply {
            row(getText(R.string.touch_test_title), icon = getDrawable(R.drawable.gp_test)) {
                startActivity(Intent(this@GameModeActivity, TouchTestActivity::class.java))
            }
            row(getText(R.string.diagnostics), icon = getDrawable(R.drawable.gp_status)) {
                status()
            }
        }
        body.addView(label(getText(R.string.license), 13, R.color.note).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPaddingRelative(dp(12), dp(8), dp(12), dp(8))
            background = ripple()
            isFocusable = true
            setOnClickListener { showLicense() }
        }, space(WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(6)
        })
    }

    private fun showLicense() {
        val terms = resources.openRawResource(R.raw.apache_license).bufferedReader().useLines { lines ->
            lines.joinToString("\n") { it.trimStart() }.trim()
        }
        AlertDialog.Builder(this).setTitle("Apache 2.0")
            .setMessage(getString(R.string.credits) + "\n\n" + terms)
            .setPositiveButton(R.string.done, null).create().let(Glass::show)
    }

    private fun openApp(pkg: String) {
        val editor = Intent(this, AppSettingsActivity::class.java)
            .putExtra(AppSettingsActivity.EXTRA_PACKAGE, pkg)
        if (pkg != GamePrefs.DEVICE) {
            // Reuse the launchable apps on this screen. An inherited entry has no
            // independent settings to copy, even if it has old manual values.
            val sources = apps.orEmpty().filter {
                it.pkg != pkg && prefs.mode(it.pkg) != GamePrefs.INHERIT
            }.map { it.pkg }
            editor.putStringArrayListExtra(AppSettingsActivity.EXTRA_SOURCES, ArrayList(sources))
        }
        startActivity(editor)
    }

    private fun pick(all: List<Entry>) {
        val content = column()
        val search = EditText(this).apply {
            hint = getText(R.string.search)
            setTextColor(getColor(R.color.ink))
            setHintTextColor(getColor(R.color.note))
            background = Glass.pill(context)
            setPaddingRelative(dp(18), dp(10), dp(18), dp(10))
            minimumHeight = dp(48)
            setSingleLine()
        }
        val list = object : ListView(this@GameModeActivity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                // Keep search results stable while filtering, shrink with the dialog and keyboard.
                val height = View.resolveSize(dp(350), heightMeasureSpec)
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            }
        }
        val empty = label(getText(R.string.empty), color = R.color.note)
        content.addView(search, space().apply {
            marginStart = dp(18); marginEnd = dp(18); topMargin = dp(8); bottomMargin = dp(8)
        })
        content.addView(empty, space().apply { marginStart = dp(20); topMargin = dp(14) })
        content.addView(list, space())
        list.divider = null
        list.emptyView = empty
        val dialog = AlertDialog.Builder(this).setTitle(R.string.add)
            .setView(content).setNegativeButton(R.string.cancel, null).create()
        val adapter = AppPickerAdapter(all)
        list.adapter = adapter
        list.setRecyclerListener { adapter.recycle(it) }
        dialog.setOnDismissListener {
            adapter.close()
            if (picker === dialog) picker = null
        }
        list.setOnItemClickListener { _, _, index, _ ->
            val entry = list.getItemAtPosition(index) as? Entry ?: return@setOnItemClickListener
            dialog.dismiss()
            prefs.addCustom(entry.pkg)
            openApp(entry.pkg)
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                adapter.filter(s?.toString().orEmpty().trim())
                list.setSelection(0)
            }
        })
        picker = dialog
        Glass.show(dialog)
    }

    private inner class AppPickerAdapter(private val all: List<Entry>) : BaseAdapter() {
        private var results = all
        private val icons = LruCache<String, Bitmap>(48)
        private val pending = mutableMapOf<ImageView, FutureTask<Bitmap?>>()
        private val size = resources.getDimensionPixelSize(R.dimen.picker_icon_size)

        fun filter(query: String) {
            results = if (query.isEmpty()) all else all.filter {
                it.name.contains(query, ignoreCase = true) || it.pkg.contains(query, ignoreCase = true)
            }
            notifyDataSetChanged()
        }

        override fun getCount() = results.size
        override fun getItem(position: Int) = results[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView ?: layoutInflater.inflate(R.layout.app_picker_row, parent, false)
            val entry = getItem(position)
            row.requireViewById<TextView>(android.R.id.text1).text = entry.name
            val icon = row.requireViewById<ImageView>(android.R.id.icon)
            pending.remove(icon)?.cancel(false)
            val cached = icons.get(entry.pkg)
            if (cached != null) {
                icon.setImageBitmap(cached)
            } else {
                icon.setImageResource(android.R.drawable.sym_def_app_icon)
                loadIcon(icon, entry.pkg)
            }
            return row
        }

        private fun loadIcon(view: ImageView, pkg: String) {
            if (loader.isShutdown) return
            val request = object : FutureTask<Bitmap?>({
                val drawable = packageManager.getApplicationIcon(pkg)
                val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                drawable.setBounds(0, 0, size, size)
                drawable.draw(Canvas(bitmap))
                bitmap
            }) {
                override fun done() {
                    if (isCancelled) return
                    runOnUiThread {
                        // A search or scroll can reuse the same row before this icon arrives.
                        if (pending[view] !== this) return@runOnUiThread
                        pending.remove(view)
                        if (isDestroyed || isFinishing) return@runOnUiThread
                        val icon = runCatching { get() }.getOrNull() ?: return@runOnUiThread
                        icons.put(pkg, icon)
                        view.setImageBitmap(icon)
                    }
                }
            }
            pending[view] = request
            loader.execute(request)
        }

        fun recycle(row: View) {
            pending.remove(row.requireViewById<ImageView>(android.R.id.icon))?.cancel(false)
        }

        fun close() {
            pending.values.forEach { it.cancel(false) }
            pending.clear()
            icons.evictAll()
        }
    }

    private fun status() {
        val values = column().apply { setPadding(dp(7), 0, dp(7), 0) }
        fun refresh() {
            values.removeAllViews()
            for ((title, value) in readStatus()) values.row(getText(title), value)
        }
        refresh()
        val content = ScrollView(this).apply {
            addView(values, MATCH_PARENT, WRAP_CONTENT)
            isVerticalScrollBarEnabled = false
        }
        val dialog = AlertDialog.Builder(this).setTitle(R.string.diagnostics)
            .setView(content)
            .setNeutralButton(R.string.refresh, null)
            .setPositiveButton(R.string.done, null).create().let(Glass::show)
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { refresh() }
    }

    private fun readStatus(): List<Pair<Int, String>> {
        val unknown = getString(R.string.unknown)
        val current = when (val scenario = ThermalProfile.read()) {
            ThermalProfile.NORMAL -> getString(R.string.normal)
            ThermalProfile.ECO -> getString(R.string.eco)
            ThermalProfile.GAME -> getString(R.string.game)
            ThermalProfile.NO_LIMITS -> getString(R.string.danger)
            ThermalProfile.VIDEO -> getString(R.string.video)
            ThermalProfile.CAMERA -> getString(R.string.camera)
            ThermalProfile.NAVIGATION -> getString(R.string.navigation)
            null -> unknown
            else -> getString(R.string.other, scenario)
        }
        val gameMode = SysfsTouchBackend.gameMode()
        val gameStatus = when (gameMode) {
            0 -> getString(R.string.read_off)
            1 -> getString(R.string.read_on)
            else -> unknown
        }
        val temp = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?.takeUnless { it == Int.MIN_VALUE }?.let { getString(R.string.temp, it / 10f) }
        val board = DangerGuard.boardTemperature()?.let { getString(R.string.temp, it / 1000f) }
        val gpu = QualcommGpu.state()
        val limits = gpu?.let { freq(it.levels[it.floor]) + " – " + freq(it.levels[it.ceiling]) }
        val last = PerformanceController.last
        val status = last?.let {
            val app = if (it.pkg == GamePrefs.DEVICE) getText(R.string.phone_profile)
                else runCatching {
                    packageManager.getApplicationInfo(it.pkg, 0).loadLabel(packageManager)
                }.getOrNull()
            (app ?: it.pkg).toString() + " · " + getString(gpuResult(it.result))
        }
        val kp = KProfile.read()?.let { kernelModeLabels().getOrNull(it) }
        val plus = GameModeService.plusState?.let { getString(plusLabel(it)) }
        val rate = if (gameMode == 1) {
            when (SysfsTouchBackend.reportMode()) {
                0 -> getString(R.string.test_rate, 240)
                1 -> getString(R.string.test_rate, 480)
                else -> null
            }
        } else null
        return listOfNotNull(
            R.string.phone_profile to selectedLabel(GamePrefs.DEVICE),
            R.string.applied to current,
            plus?.let { R.string.danger_status to it },
            R.string.battery to (temp ?: unknown),
            R.string.danger_sensor to (board ?: unknown),
            R.string.gpu_limits to (limits ?: unknown),
            kp?.let { R.string.kp to it },
            R.string.touch_enabled to gameStatus,
            rate?.let { R.string.touch_report to it },
            status?.let { R.string.gpu_state to it },
        )
    }
}
