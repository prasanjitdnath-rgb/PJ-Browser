package com.pj.browser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.concurrent.Executors

/** Saved logins. Locked behind fingerprint / screen lock, hidden from screenshots and the recents screen. */
class PasswordsActivity : AppCompatActivity() {

    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private var items: List<Vault.Cred> = emptyList()
    private val io = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())

    private val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = items.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            object : RecyclerView.ViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_password, parent, false)) {}

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, pos: Int) {
            val c = items[pos]
            val host = c.origin.removePrefix("https://")
            h.itemView.findViewById<TextView>(R.id.letter).text = host.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
            h.itemView.findViewById<TextView>(R.id.site).text = host
            h.itemView.findViewById<TextView>(R.id.user).text = c.user.ifBlank { "(no username)" }
            h.itemView.setOnClickListener { Auth.require(this@PasswordsActivity, host) { options(c) } }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_passwords)
        Anim.pressAll(findViewById(android.R.id.content))
        val tb = findViewById<MaterialToolbar>(R.id.toolbar)
        tb.title = "Passwords"
        tb.setNavigationIcon(R.drawable.ic_arrow_back)
        tb.setNavigationOnClickListener { finish() }
        list = findViewById(R.id.list)
        empty = findViewById(R.id.empty)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        list.visibility = View.INVISIBLE
        Auth.lock() // always ask when this screen is opened
        Auth.require(this, "Saved passwords") { load() }
    }

    override fun onResume() {
        super.onResume()
        if (!Auth.fresh() && Prefs.authFill && list.visibility == View.VISIBLE) {
            list.visibility = View.INVISIBLE
            Auth.require(this, "Saved passwords") { load() }
        }
    }

    override fun onStop() {
        super.onStop()
        if (Prefs.authFill) Auth.lock()
    }

    private fun load() {
        io.execute {
            val data = try { Vault.all(this) } catch (_: Exception) { emptyList() }
            val lost = Vault.undecryptable
            ui.post {
                items = data
                adapter.notifyDataSetChanged()
                list.visibility = View.VISIBLE
                list.scheduleLayoutAnimation()
                empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                if (lost > 0) Toast.makeText(this, "$lost saved login(s) can no longer be opened (the phone's lock or key changed)", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun options(c: Vault.Cred) {
        val host = c.origin.removePrefix("https://")
        MaterialAlertDialogBuilder(this)
            .setTitle(host)
            .setItems(arrayOf("Show password", "Copy password", "Copy username", "Change password", "Delete")) { _, i ->
                when (i) {
                    0 -> reveal(c)
                    1 -> copy("Password", c.pass, true)
                    2 -> copy("Username", c.user, false)
                    3 -> change(c)
                    4 -> confirmDelete(c)
                }
            }
            .show()
    }

    private fun reveal(c: Vault.Cred) {
        val d = MaterialAlertDialogBuilder(this)
            .setTitle(c.origin.removePrefix("https://"))
            .setMessage("Username: ${c.user.ifBlank { "(none)" }}\nPassword: ${c.pass}")
            .setPositiveButton("Close", null)
            .show()
        ui.postDelayed({ if (d.isShowing) d.dismiss() }, 15_000) // hides itself
    }

    private fun copy(label: String, value: String, sensitive: Boolean) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText(label, value)
        if (sensitive) clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        cm.setPrimaryClip(clip)
        Toast.makeText(this, if (sensitive) "$label copied - cleared in 30 s" else "$label copied", Toast.LENGTH_SHORT).show()
        if (sensitive) ui.postDelayed({
            try {
                if (cm.primaryClip?.getItemAt(0)?.text?.toString() == value) cm.setPrimaryClip(ClipData.newPlainText("", ""))
            } catch (_: Exception) {
            }
        }, 30_000)
    }

    private fun change(c: Vault.Cred) {
        val dp = resources.displayMetrics.density
        val et = EditText(this).apply {
            hint = "New password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine()
        }
        val box = android.widget.FrameLayout(this).apply {
            setPadding((22 * dp).toInt(), (10 * dp).toInt(), (22 * dp).toInt(), 0)
            addView(et)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Change saved password")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val p = et.text.toString()
                if (p.isNotEmpty()) io.execute {
                    try { Vault.update(this, c, c.user, p) } catch (_: Exception) {}
                    ui.post { load() }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmDelete(c: Vault.Cred) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete this login?")
            .setMessage(c.origin.removePrefix("https://") + "\n" + c.user)
            .setPositiveButton("Delete") { _, _ ->
                io.execute {
                    try { Vault.delete(this, c.id) } catch (_: Exception) {}
                    ui.post { load() }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
