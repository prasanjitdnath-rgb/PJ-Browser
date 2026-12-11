package com.pj.browser

import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Add, edit, remove and order the speech-to-speech providers used for live dubbing (top = tried first). */
class DubProvidersActivity : AppCompatActivity() {

    private var items = mutableListOf<StsProvider>()
    private lateinit var empty: View
    private val adapter = ProviderAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_dub_providers)
        Anim.pressAll(findViewById(android.R.id.content))
        val tb = findViewById<MaterialToolbar>(R.id.toolbar)
        tb.title = "Dubbing providers"
        tb.setNavigationIcon(R.drawable.ic_arrow_back)
        tb.setNavigationOnClickListener { finish() }
        empty = findViewById(R.id.empty)
        val list = findViewById<RecyclerView>(R.id.list)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        findViewById<View>(R.id.btnAdd).setOnClickListener { pickTypeThenEdit() }
        items = DubProviders.list()
        refresh()
    }

    private fun refresh() {
        adapter.notifyDataSetChanged()
        empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun persist() {
        DubProviders.save(items)
        refresh()
    }

    private fun pickTypeThenEdit() {
        val types = StsType.values()
        MaterialAlertDialogBuilder(this)
            .setTitle("Add provider")
            .setItems(types.map { it.label }.toTypedArray()) { _, i -> edit(DubProviders.newProvider(types[i]), true) }
            .show()
    }

    private fun edit(p: StsProvider, isNew: Boolean) {
        val dp = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22 * dp).toInt(), (10 * dp).toInt(), (22 * dp).toInt(), 0)
        }
        fun field(hint: String, value: String, password: Boolean = false) = EditText(this).apply {
            setText(value); this.hint = hint; setSingleLine()
            if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val types = StsType.values()
        val typeSp = Spinner(this).apply {
            adapter = ArrayAdapter(this@DubProvidersActivity, android.R.layout.simple_spinner_dropdown_item, types.map { it.label })
            setSelection(types.indexOf(p.type))
        }
        val name = field("Name", p.name)
        val key = field("API key", p.apiKey, true)
        val model = field("Model", p.model)
        val url = field("Server address (optional)", p.url)
        val voice = field("Voice (optional, OpenAI-style models)", p.voice)
        // changing the type fills in that type's usual model unless the user typed their own
        var lastType = p.type
        typeSp.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val t = types[pos]
                if (t != lastType) {
                    if (model.text.toString().isBlank() || model.text.toString() == lastType.defaultModel) model.setText(t.defaultModel)
                    if (name.text.toString() == lastType.label) name.setText(t.label)
                    lastType = t
                }
                voice.visibility = if (t == StsType.OPENAI_REALTIME) View.VISIBLE else View.GONE
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }
        listOf<View>(typeSp, name, key, model, url, voice).forEach { box.addView(it) }
        val note = TextView(this).apply {
            text = when {
                p.type == StsType.OPENAI_TRANSLATE -> "OpenAI's translator speaks Hindi but not Bengali - add Gemini Live or a Realtime model for Bengali."
                else -> "The API key is stored encrypted on this phone."
            }
            textSize = 12f
            setPadding(0, (10 * dp).toInt(), 0, 0)
        }
        box.addView(note)
        MaterialAlertDialogBuilder(this)
            .setTitle(if (isNew) "Add provider" else "Edit provider")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val t = types[typeSp.selectedItemPosition]
                if (key.text.toString().isBlank()) {
                    Toast.makeText(this, "An API key is needed", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                p.type = t
                p.name = name.text.toString().trim().ifEmpty { t.label }
                p.apiKey = key.text.toString().trim()
                p.model = model.text.toString().trim().ifEmpty { t.defaultModel }
                p.url = url.text.toString().trim()
                p.voice = voice.text.toString().trim()
                if (isNew) items.add(p)
                persist()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private inner class ProviderAdapter : RecyclerView.Adapter<ProviderAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val prio: TextView = v.findViewById(R.id.prio)
            val name: TextView = v.findViewById(R.id.name)
            val sub: TextView = v.findViewById(R.id.sub)
            val up: ImageButton = v.findViewById(R.id.up)
            val down: ImageButton = v.findViewById(R.id.down)
            val on: SwitchCompat = v.findViewById(R.id.on)
            val del: ImageButton = v.findViewById(R.id.del)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_provider, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val p = items[pos]
            h.prio.text = (pos + 1).toString()
            h.name.text = p.name
            h.sub.text = p.type.label + " \u2022 " + p.model + if (p.apiKey.isBlank()) " \u2022 key missing" else ""
            h.up.alpha = if (pos == 0) 0.3f else 1f
            h.down.alpha = if (pos == items.size - 1) 0.3f else 1f
            h.on.setOnCheckedChangeListener(null)
            h.on.isChecked = p.enabled
            h.on.setOnCheckedChangeListener { _, c -> p.enabled = c; DubProviders.save(items) }
            h.up.setOnClickListener {
                val i = h.bindingAdapterPosition
                if (i > 0) { items.add(i - 1, items.removeAt(i)); persist() }
            }
            h.down.setOnClickListener {
                val i = h.bindingAdapterPosition
                if (i != RecyclerView.NO_POSITION && i < items.size - 1) { items.add(i + 1, items.removeAt(i)); persist() }
            }
            h.del.setOnClickListener {
                val i = h.bindingAdapterPosition
                if (i == RecyclerView.NO_POSITION) return@setOnClickListener
                MaterialAlertDialogBuilder(this@DubProvidersActivity)
                    .setTitle("Remove ${items[i].name}?")
                    .setPositiveButton("Remove") { _, _ -> items.removeAt(i); persist() }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
            h.itemView.setOnClickListener {
                val i = h.bindingAdapterPosition
                if (i != RecyclerView.NO_POSITION) edit(items[i], false)
            }
        }
    }
}
