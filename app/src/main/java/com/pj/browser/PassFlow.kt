package com.pj.browser

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import org.json.JSONObject
import java.util.concurrent.Executors

/** Fingerprint / face / screen-lock check before saved passwords are used or shown (remembered for 60 s). */
object Auth {
    private var last = 0L
    private const val SESSION_MS = 60_000L

    fun fresh(): Boolean = SystemClock.elapsedRealtime() - last < SESSION_MS
    fun touch() { last = SystemClock.elapsedRealtime() }
    fun lock() { last = 0L }

    fun require(act: AppCompatActivity, reason: String, onOk: () -> Unit) {
        if (!Prefs.authFill || fresh()) { onOk(); return }
        val allowed = BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        if (BiometricManager.from(act).canAuthenticate(allowed) != BiometricManager.BIOMETRIC_SUCCESS) {
            Toast.makeText(act, "Set a screen lock (PIN, pattern or fingerprint) to use saved passwords", Toast.LENGTH_LONG).show()
            return
        }
        val prompt = BiometricPrompt(act, ContextCompat.getMainExecutor(act), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                touch()
                onOk()
            }
        })
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle("Unlock saved passwords")
                .setSubtitle(reason)
                .setAllowedAuthenticators(allowed)
                .build()
        )
    }
}

class PendingCred(
    val origin: String, val user: String, val pass: String, val old: String, val change: Boolean, val at: Long
)

/**
 * Glue between the page scripts and the [Vault]: offers to save / update a password after a login or
 * password change actually worked, and offers (never forces) to fill a saved login on its own site.
 */
class PassFlow(private val act: AppCompatActivity) {
    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var hinted = false

    private val noPwJs =
        "(function(){var a=document.querySelectorAll('input[type=password]');for(var i=0;i<a.length;i++){var r=a[i].getBoundingClientRect();if(r.width>1&&r.height>1)return 1}return 0})()"

    // ------------------------------------------------------------------ capture

    fun onCred(tab: Tab, origin: String, d: JSONObject) {
        val pass = d.optString("pass", "")
        if (pass.isEmpty() || pass.length > 256) return
        val user = d.optString("user", "").take(200)
        tab.pendingCred = PendingCred(origin, user, pass, d.optString("old", "").take(256), d.optBoolean("change", false), SystemClock.elapsedRealtime())
        for (delay in longArrayOf(1500, 4000, 9000, 20000)) ui.postDelayed({ evaluate(tab) }, delay)
    }

    /** Called when a page finished loading: a successful login usually navigates away from the form. */
    fun pageFinished(tab: Tab) {
        if (tab.pendingCred != null) evaluate(tab)
    }

    private fun evaluate(tab: Tab) {
        val p = tab.pendingCred ?: return
        if (act.isFinishing) return
        if (SystemClock.elapsedRealtime() - p.at > 45_000) { tab.pendingCred = null; return }
        tab.webView.evaluateJavascript(noPwJs) { r ->
            if (r == "0" && tab.pendingCred === p) {
                tab.pendingCred = null
                offer(p)
            }
        }
    }

    private fun offer(p: PendingCred) {
        if (!Prefs.savePasswords) return
        if (!Vault.available(act)) {
            if (!hinted) { hinted = true; Toast.makeText(act, "Set a screen lock to let PJ Browser save passwords", Toast.LENGTH_LONG).show() }
            return
        }
        io.execute {
            try {
                if (Vault.isNever(act, p.origin)) return@execute
                val existing = Vault.find(act, p.origin)
                val same = existing.firstOrNull { it.user == p.user && p.user.isNotEmpty() }
                val target: Vault.Cred? = if (p.change) {
                    same ?: existing.firstOrNull { it.pass == p.old } ?: existing.singleOrNull()
                } else same
                ui.post {
                    when {
                        target != null && target.pass == p.pass -> {}
                        target != null -> askUpdate(p, target)
                        else -> askSave(p)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun host(origin: String) = origin.removePrefix("https://")

    private fun askSave(p: PendingCred) {
        if (act.isFinishing) return
        MaterialAlertDialogBuilder(act)
            .setTitle("Save password?")
            .setMessage("Site: ${host(p.origin)}\nUsername: ${p.user.ifBlank { "(none)" }}\nPassword: \u2022\u2022\u2022\u2022\u2022\u2022\u2022\u2022\n\nStored encrypted on this phone only.")
            .setPositiveButton("Save") { _, _ ->
                io.execute { try { Vault.save(act, p.origin, p.user, p.pass) } catch (_: Exception) {} }
                Toast.makeText(act, "Password saved", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Never for this site") { _, _ -> io.execute { try { Vault.never(act, p.origin) } catch (_: Exception) {} } }
            .setNegativeButton("Not now", null)
            .show()
    }

    private fun askUpdate(p: PendingCred, t: Vault.Cred) {
        if (act.isFinishing) return
        MaterialAlertDialogBuilder(act)
            .setTitle("Update saved password?")
            .setMessage("Site: ${host(p.origin)}\nUsername: ${t.user.ifBlank { "(none)" }}\n\nThe password you just used is different from the saved one.")
            .setPositiveButton("Update") { _, _ ->
                io.execute { try { Vault.update(act, t, t.user.ifBlank { p.user }, p.pass) } catch (_: Exception) {} }
                Toast.makeText(act, "Password updated", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Not now", null)
            .show()
    }

    // ------------------------------------------------------------------ fill

    fun onForm(tab: Tab, origin: String) {
        if (!Prefs.savePasswords || tab.incognito) return
        val url = tab.webView.url ?: return
        if (tab.fillShown == url) return
        io.execute {
            try {
                if (Vault.count(act, origin) == 0) return@execute
                ui.post {
                    if (act.isFinishing || tab.fillShown == url) return@post
                    tab.fillShown = url
                    Snackbar.make(act.findViewById(android.R.id.content), "Saved login for ${host(origin)}", 9000)
                        .setAction("Fill") { fill(tab, origin) }
                        .show()
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun fill(tab: Tab, origin: String) {
        Auth.require(act, host(origin)) {
            io.execute {
                try {
                    val list = Vault.find(act, origin)
                    ui.post {
                        // the page may have changed while the unlock prompt was open
                        if (Vault.originOf(tab.webView.url) != origin) return@post
                        when {
                            list.isEmpty() -> Toast.makeText(act, "No saved login could be opened", Toast.LENGTH_SHORT).show()
                            list.size == 1 -> inject(tab, list[0])
                            else -> MaterialAlertDialogBuilder(act)
                                .setTitle("Choose a login")
                                .setItems(list.map { it.user.ifBlank { "(no username)" } }.toTypedArray()) { _, i -> inject(tab, list[i]) }
                                .show()
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun inject(tab: Tab, c: Vault.Cred) {
        val js = "(function(u,p){" +
            "var set=function(el,v){var d=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value');d.set.call(el,v);" +
            "el.dispatchEvent(new Event('input',{bubbles:true}));el.dispatchEvent(new Event('change',{bubbles:true}));};" +
            "var vis=function(e){var r=e.getBoundingClientRect();return r.width>1&&r.height>1&&getComputedStyle(e).visibility!=='hidden';};" +
            "var pw=null,a=document.querySelectorAll('input[type=password]');for(var i=0;i<a.length;i++){if(vis(a[i])){pw=a[i];break}}" +
            "if(!pw)return 0;" +
            "if(u){var s=(pw.form||document).querySelectorAll('input:not([type]),input[type=text],input[type=email],input[type=tel],input[type=url]'),b=null;" +
            "for(var j=0;j<s.length;j++){var x=s[j];if(!x.disabled&&vis(x)&&(x.compareDocumentPosition(pw)&4))b=x}if(b)set(b,u)}" +
            "set(pw,p);return 1})(" + JSONObject.quote(c.user) + "," + JSONObject.quote(c.pass) + ")"
        tab.webView.evaluateJavascript(js, null)
    }
}
