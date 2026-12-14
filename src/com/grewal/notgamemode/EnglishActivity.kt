/*
 * SPDX-License-Identifier: Apache-2.0
 * Takt, 2026.
 */
package com.grewal.notgamemode

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/** Scope language, number formatting and layout direction to this activity.
 * Do not change Android's locale or the shared system process defaults. */
abstract class EnglishActivity : Activity() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        applyOverrideConfiguration(Configuration().apply {
            setLocale(Locale.ENGLISH)
            setLayoutDirection(Locale.ENGLISH)
        })
    }
}
