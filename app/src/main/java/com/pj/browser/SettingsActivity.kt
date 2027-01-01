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
        private var backupPassword = ""
        private val saveBackup = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            if (uri != null) work("Backup saved") { ctx ->
                val bytes = Backup.export(ctx, backupPassword)
                ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) }
            }
        }

        private val openBackup = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) askPassword { pass ->
                work("Backup imported. Restart the browser.") { ctx ->
                    Backup.import(ctx, pass, ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
                }
            }
        }

        private fun work(done: String, job: (android.content.Context) -> Unit) {
            val ctx = requireContext().applicationContext
            Thread {
                val msg = try { job(ctx); done } catch (_: Exception) { "Failed: wrong password, damaged file or no screen lock" }
                android.os.Handler(android.os.Looper.getMainLooper()).post { Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show() }
            }.start()
        }

        private fun askPassword(ok: (String) -> Unit) {
            val box = android.widget.EditText(requireContext())
            box.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            AlertDialog.Builder(requireContext())
                .setTitle("Backup password (8+ characters)")
                .setView(box)
                .setPositiveButton("OK") { _, _ ->
                    val p = box.text.toString()
                    if (p.length >= 8) ok(p) else Toast.makeText(requireContext(), "Password too short", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancel", null).show()
        }

        private fun unlock(ok: () -> Unit) = Auth.require(requireActivity() as AppCompatActivity, "Backup includes saved passwords") { ok() }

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
            findPreference<Preference>("backup_export")?.setOnPreferenceClickListener {
                unlock { askPassword { backupPassword = it; saveBackup.launch("pj-browser.pjbackup") } }; true
            }
            findPreference<Preference>("backup_import")?.setOnPreferenceClickListener {
                unlock { openBackup.launch(arrayOf("*/*")) }; true
            }
            findPreference<Preference>("open_passwords")?.setOnPreferenceClickListener {
                startActivity(android.content.Intent(requireContext(), PasswordsActivity::class.java)); true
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
