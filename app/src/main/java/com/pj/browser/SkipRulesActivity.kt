package com.pj.browser

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar

/** Manage the auto-skip (ad "Skip" button) rules: website + button text and/or CSS selector. */
class SkipRulesActivity : AppCompatActivity() {

    companion object {
        /** Simple form: website, button text, optional CSS selector. */
        fun showDialog(ctx: Context, existing: SkipRule?, prefillSite: String?, onSaved: (SkipRule) -> Unit) {
            val dp = ctx.resources.displayMetrics.density
            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((22 * dp).toInt(), (10 * dp).toInt(), (22 * dp).toInt(), 0)
            }
            val site = EditText(ctx).apply {
                setText(existing?.site ?: prefillSite ?: ""); hint = "Website  (e.g. youtube.com  or  * for all)"; setSingleLine()
            }
            val text = EditText(ctx).apply {
                setText(existing?.text ?: "Skip"); hint = "Button text  (e.g. Skip)"; setSingleLine()
            }
            val sel = EditText(ctx).apply {
                setText(existing?.selector ?: ""); hint = "CSS selector  (optional, e.g. .skip-button)"; setSingleLine()
            }
            val img = EditText(ctx).apply {
                setText(existing?.image ?: ""); hint = "Image / icon keyword  (optional, e.g. skip-ad  -  or  skipicon  for the \u25B6| symbol)"; setSingleLine()
            }
            box.addView(site); box.addView(text); box.addView(sel); box.addView(img)
            AlertDialog.Builder(ctx)
                .setTitle(if (existing == null) "Add auto-skip rule" else "Edit auto-skip rule")
                .setView(box)
                .setPositiveButton("Save") { _, _ ->
                    val s = site.text.toString().trim().lowercase().removePrefix("https://").removePrefix("http://")
                        .removePrefix("www.").substringBefore('/').ifEmpty { "*" }
                    val t = text.text.toString().trim()
                    val q = sel.text.toString().trim()
                    val im = img.text.toString().trim()
                    if (t.isEmpty() && q.isEmpty() && im.isEmpty()) {
                        Toast.makeText(ctx, "Enter the button text, a CSS selector or an image keyword", Toast.LENGTH_SHORT).show()
                    } else {
                        onSaved(SkipRule(s, t, q, im, existing?.enabled ?: true))
                    }
                }
                .setNegativeButton("Cancel", null).show()
        }
    }

    private var rules = mutableListOf<SkipRule>()
    private lateinit var adapter: RuleAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_skip_rules)
        Anim.pressAll(findViewById(android.R.id.content))
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = "Auto-skip rules"

        rules = SkipRules.list().toMutableList()
        adapter = RuleAdapter()
        val list = findViewById<RecyclerView>(R.id.list)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        findViewById<View>(R.id.btnAdd).setOnClickListener {
            showDialog(this, null, null) { r -> rules.add(r); persist() }
        }
    }

    private fun persist() {
        SkipRules.save(rules)
        adapter.notifyDataSetChanged()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "Reset to defaults")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            1 -> { SkipRules.reset(); rules = SkipRules.list().toMutableList(); adapter.notifyDataSetChanged() }
            android.R.id.home -> finish()
        }
        return true
    }

    private inner class RuleAdapter : RecyclerView.Adapter<RuleAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val site: TextView = v.findViewById(R.id.ruleSite)
            val what: TextView = v.findViewById(R.id.ruleWhat)
            val sw: SwitchCompat = v.findViewById(R.id.ruleSwitch)
            val del: ImageButton = v.findViewById(R.id.ruleDelete)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_rule, parent, false))

        override fun getItemCount() = rules.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val r = rules[position]
            h.site.text = if (r.site == "*") "All websites" else r.site
            h.what.text = buildString {
                if (r.text.isNotEmpty()) append("Button text: ").append(r.text)
                if (r.selector.isNotEmpty()) { if (isNotEmpty()) append("\n"); append("Selector: ").append(r.selector) }
                if (r.image.isNotEmpty()) { if (isNotEmpty()) append("\n"); append("Image: ").append(r.image) }
            }
            h.sw.setOnCheckedChangeListener(null)
            h.sw.isChecked = r.enabled
            h.sw.setOnCheckedChangeListener { _, on ->
                val i = h.bindingAdapterPosition
                if (i != RecyclerView.NO_POSITION) { rules[i] = rules[i].copy(enabled = on); SkipRules.save(rules) }
            }
            h.del.setOnClickListener {
                val i = h.bindingAdapterPosition
                if (i != RecyclerView.NO_POSITION) { rules.removeAt(i); persist() }
            }
            h.itemView.setOnClickListener {
                val i = h.bindingAdapterPosition
                if (i != RecyclerView.NO_POSITION) {
                    showDialog(this@SkipRulesActivity, rules[i], null) { nr -> rules[i] = nr; persist() }
                }
            }
        }
    }
}
