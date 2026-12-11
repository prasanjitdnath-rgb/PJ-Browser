package com.pj.browser

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.google.android.material.appbar.MaterialToolbar

class SettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        Anim.pressAll(findViewById(android.R.id.content))
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = "Browser Settings"
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction().replace(R.id.settingsContainer, SettingsFragment()).commit()
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    class SettingsFragment : PreferenceFragmentCompat() {
        override fun onViewCreated(view: android.view.View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)
            listView?.let {
                it.layoutAnimation = android.view.animation.AnimationUtils.loadLayoutAnimation(requireContext(), R.anim.layout_rise)
                it.scheduleLayoutAnimation()
            }
        }

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            setPreferencesFromResource(R.xml.preferences, rootKey)

            findPreference<EditTextPreference>("proxy_port")?.setOnBindEditTextListener {
                it.inputType = InputType.TYPE_CLASS_NUMBER
            }
            findPreference<EditTextPreference>("proxy_host")?.setOnBindEditTextListener {
                it.inputType = InputType.TYPE_TEXT_VARIATION_URI
            }

            findPreference<Preference>("adblock_sites")?.setOnPreferenceClickListener {
                val list = AdBlocker.allowedSites()
                if (list.isEmpty()) {
                    android.widget.Toast.makeText(requireContext(), "No sites are excluded - the ad blocker works everywhere", android.widget.Toast.LENGTH_LONG).show()
                } else {
                    com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                        .setTitle("Ad blocker is off on")
                        .setItems(list.toTypedArray()) { _, i -> AdBlocker.blockSiteAgain(list[i]) }
                        .setNegativeButton("Close", null)
                        .show()
                }
                true
            }
            findPreference<Preference>("open_passwords")?.setOnPreferenceClickListener {
                startActivity(android.content.Intent(requireContext(), PasswordsActivity::class.java)); true
            }
            findPreference<Preference>("dub_providers")?.setOnPreferenceClickListener {
                startActivity(android.content.Intent(requireContext(), DubProvidersActivity::class.java)); true
            }

            findPreference<Preference>("vpn_settings")?.setOnPreferenceClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_VPN_SETTINGS))
                } catch (_: Exception) {
                    Toast.makeText(requireContext(), "Open Android Settings → Network → VPN", Toast.LENGTH_LONG).show()
                }
                true
            }

            findPreference<Preference>("clear_data")?.setOnPreferenceClickListener {
                AlertDialog.Builder(requireContext())
                    .setTitle("Clear browsing data?")
                    .setMessage("Cookies, cache, site data and history will be removed.")
                    .setPositiveButton("Clear") { _, _ ->
                        CookieManager.getInstance().removeAllCookies(null)
                        WebStorage.getInstance().deleteAllData()
                        UrlStore(requireContext(), "history", 200).clear()
                        Prefs.put("pending_clear", true)
                        Toast.makeText(requireContext(), "Browsing data cleared", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Cancel", null).show()
                true
            }

            findPreference<Preference>("clear_positions")?.setOnPreferenceClickListener {
                ResumeStore.clearAll()
                Toast.makeText(requireContext(), "Saved positions cleared", Toast.LENGTH_SHORT).show()
                true
            }

            findPreference<Preference>("skip_rules")?.setOnPreferenceClickListener {
                startActivity(Intent(requireContext(), SkipRulesActivity::class.java))
                true
            }

            findPreference<Preference>("reset_shortcuts")?.setOnPreferenceClickListener {
                ShortcutStore.reset(requireContext())
                Toast.makeText(requireContext(), "Home shortcuts restored", Toast.LENGTH_SHORT).show()
                true
            }

            findPreference<Preference>("reset_settings")?.setOnPreferenceClickListener {
                AlertDialog.Builder(requireContext())
                    .setTitle("Reset all settings?")
                    .setPositiveButton("Reset") { _, _ ->
                        Prefs.raw.edit().clear().apply()
                        requireActivity().recreate()
                    }
                    .setNegativeButton("Cancel", null).show()
                true
            }

            val ctx = requireContext()
            val version = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (_: Exception) { "" }
            findPreference<Preference>("version")?.summary = "Version $version"
            findPreference<Preference>("owner_fb")?.setOnPreferenceClickListener {
                val u = android.net.Uri.parse("https://www.facebook.com/share/1DYyXnhiNJ/")
                try {
                    // open it inside PJ Browser itself
                    startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, u).setPackage(ctx.packageName))
                } catch (_: Exception) {
                    try { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, u)) } catch (_: Exception) {}
                }
                true
            }
        }
    }
}
