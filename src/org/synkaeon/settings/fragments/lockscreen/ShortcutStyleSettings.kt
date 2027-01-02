/*
 * SPDX-FileCopyrightText: Synkaeon
 * SPDX-License-Identifier: Apache-2.0
 */

package org.synkaeon.settings.fragments.lockscreen

import android.os.Bundle
import com.android.internal.logging.nano.MetricsProto
import com.android.settings.R
import com.android.settings.SettingsPreferenceFragment

/** The look of the two shortcuts at the bottom of the lock screen. */
class ShortcutStyleSettings : SettingsPreferenceFragment() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.lockscreen_shortcut_settings, rootKey)
    }

    override fun getMetricsCategory(): Int = MetricsProto.MetricsEvent.AEONLAB
}
