package com.pj.browser

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.format.DateFormat
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.webkit.CookieManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import okhttp3.Request
import org.json.JSONObject
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * The panel that opens when you tap the lock in the address bar: is the connection secure, who owns the certificate,
 * which server (IP address, country, hosting provider) the site runs on, when the domain was created / updated / expires,
 * the registrar, the domain contacts, cookies and when you last visited it. The X button closes it.
 */
object SiteInfo {

    private fun color(act: Activity, attr: Int): Int {
        val a = act.obtainStyledAttributes(intArrayOf(attr))
        return try { a.getColor(0, Color.WHITE) } finally { a.recycle() }
    }

    private class Row(val root: View, val sub: TextView)

    private fun row(act: Activity, icon: Int, title: String, sub: String?, onClick: (() -> Unit)? = null): Row {
        val dp = act.resources.displayMetrics.density
        val r = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((22 * dp).toInt(), (14 * dp).toInt(), (18 * dp).toInt(), (14 * dp).toInt())
            if (onClick != null) {
                val tv = TypedValue()
                act.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
                setBackgroundResource(tv.resourceId)
                setOnClickListener { onClick() }
            }
        }
        r.addView(ImageView(act).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(color(act, android.R.attr.textColorPrimary))
            layoutParams = LinearLayout.LayoutParams((26 * dp).toInt(), (26 * dp).toInt())
        })
        val col = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = (20 * dp).toInt() }
        }
        col.addView(TextView(act).apply {
            text = title
            textSize = 19f
            setTextColor(color(act, android.R.attr.textColorPrimary))
        })
        val subTv = TextView(act).apply {
            textSize = 15f
            setTextColor(color(act, android.R.attr.textColorSecondary))
            if (sub.isNullOrEmpty()) visibility = View.GONE else text = sub
        }
        col.addView(subTv)
        r.addView(col)
        return Row(r, subTv)
    }

    private fun divider(act: Activity) = View(act).apply {
        setBackgroundColor(0x33FFFFFF)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
    }

    private fun setSub(act: Activity, tv: TextView, text: CharSequence) = act.runOnUiThread {
        tv.visibility = View.VISIBLE
        tv.text = text
    }

    fun show(act: Activity, tab: Tab, history: UrlStore, openUrl: (String) -> Unit) {
        val url = tab.webView.url ?: tab.url
        val uri = Uri.parse(url)
        val host = uri.host
        if (host.isNullOrEmpty()) {
            Toast.makeText(act, "No site details for this page", Toast.LENGTH_SHORT).show()
            return
        }
        val secure = url.startsWith("https://")
        val cert = tab.webView.certificate
        val dlg = Dialog(act)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val dp = act.resources.displayMetrics.density

        // header: logo + site name centred together, X button at the right
        val head = FrameLayout(act)
        val title = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding((56 * dp).toInt(), (20 * dp).toInt(), (56 * dp).toInt(), (14 * dp).toInt())
        }
        val fav = Favicons.file(act, host)?.let { try { android.graphics.BitmapFactory.decodeFile(it.path) } catch (_: Throwable) { null } }
        title.addView(ImageView(act).apply {
            if (fav != null) setImageBitmap(fav) else {
                setImageResource(R.drawable.ic_globe)
                imageTintList = ColorStateList.valueOf(color(act, android.R.attr.textColorSecondary))
            }
            layoutParams = LinearLayout.LayoutParams((30 * dp).toInt(), (30 * dp).toInt()).apply { marginEnd = (12 * dp).toInt() }
        })
        title.addView(TextView(act).apply {
            text = host
            textSize = 24f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(color(act, android.R.attr.textColorPrimary))
        })
        head.addView(title, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        head.addView(ImageButton(act).apply {
            setImageResource(R.drawable.ic_close)
            imageTintList = ColorStateList.valueOf(color(act, android.R.attr.textColorPrimary))
            val tv = TypedValue()
            act.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
            setBackgroundResource(tv.resourceId)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding((10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt())
            contentDescription = "Close"
            setOnClickListener { dlg.dismiss() }
        }, FrameLayout.LayoutParams((46 * dp).toInt(), (46 * dp).toInt(), Gravity.TOP or Gravity.END).apply {
            topMargin = (14 * dp).toInt(); marginEnd = (8 * dp).toInt()
        })
        box.addView(head)

        // connection + certificate
        val issuer = cert?.issuedBy?.let { it.oName?.takeIf { s -> s.isNotBlank() } ?: it.cName }
        val until = cert?.validNotAfterDate?.let { DateFormat.getMediumDateFormat(act).format(it) }
        val connSub = when {
            !secure -> "Information you send or receive could be seen by others. Do not enter passwords here."
            cert == null -> "Encrypted (HTTPS). Certificate details are not available for this page."
            else -> "Certificate issued by ${issuer ?: "unknown"}" + (if (until != null) " - valid until $until" else "")
        }
        box.addView(divider(act))
        box.addView(row(act, if (secure) R.drawable.ic_lock else R.drawable.ic_lock_open,
            if (secure) "Connection is secure" else "Connection is not secure", connSub).root)

        // who owns the certificate (organization-validated certificates name the company)
        val owner = cert?.issuedTo?.oName?.takeIf { it.isNotBlank() }
        box.addView(divider(act))
        box.addView(row(act, R.drawable.ic_info, "Site owner (from the certificate)",
            when {
                !secure -> "Not available: this page is not using HTTPS"
                owner != null -> owner
                else -> "Not named by the certificate (domain-validated). Tap for the domain registration (WHOIS)."
            }) { dlg.dismiss(); openUrl("https://who.is/whois/$host") }.root)

        // domain registration (RDAP): dates, registrar, contacts - filled in a moment
        val showDomain = DomainInfo.registrable(host).isNotEmpty()
        val datesRow = row(act, R.drawable.ic_event, "Domain dates", "Looking up...")
        val registrarRow = row(act, R.drawable.ic_business, "Registrar", "Looking up...")
        val contactsRow = row(act, R.drawable.ic_contacts, "Domain contacts", "Looking up...")
        if (showDomain) {
            listOf(datesRow, registrarRow, contactsRow).forEach {
                it.sub.setTextIsSelectable(true)
                box.addView(divider(act)); box.addView(it.root)
            }
        }

        // server: IP address, location, provider (filled in a moment)
        val ipRow = row(act, R.drawable.ic_dns, "IP address", "Looking up...")
        val geoRow = row(act, R.drawable.ic_place, "Server location", "Looking up...")
        box.addView(divider(act)); box.addView(ipRow.root)
        box.addView(divider(act)); box.addView(geoRow.root)

        // cookies
        val cookieStr = try { CookieManager.getInstance().getCookie(url) } catch (_: Exception) { null }
        val cookieCount = cookieStr?.split(';')?.count { it.isNotBlank() } ?: 0
        val third = if (Prefs.blockThirdPartyCookies) "Third-party cookies blocked" else "Third-party cookies allowed"
        box.addView(divider(act))
        box.addView(row(act, R.drawable.ic_cookie, "Cookies and site data", "$cookieCount cookies here - $third") {
            MaterialAlertDialogBuilder(act)
                .setTitle("Clear cookies for $host?")
                .setMessage("You will be signed out of this site.")
                .setPositiveButton("Clear") { _, _ ->
                    cookieStr?.split(';')?.forEach { c ->
                        val name = c.substringBefore('=').trim()
                        if (name.isNotEmpty()) {
                            CookieManager.getInstance().setCookie(url, "$name=; Max-Age=0; Path=/")
                            CookieManager.getInstance().setCookie(url, "$name=; Max-Age=0; Path=/; Domain=$host")
                        }
                    }
                    CookieManager.getInstance().flush()
                    Toast.makeText(act, "Cookies cleared", Toast.LENGTH_SHORT).show()
                    dlg.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }.root)

        // last visit
        val last = history.list().firstOrNull { Uri.parse(it.url).host == host && it.time > 0 }
        val lastText = when {
            last == null || tab.incognito -> "First visit"
            android.text.format.DateUtils.isToday(last.time) -> "Last visited today"
            else -> "Last visited " + DateFormat.getMediumDateFormat(act).format(Date(last.time))
        }
        box.addView(divider(act))
        box.addView(row(act, R.drawable.ic_history, lastText, null).root)

        // about this page
        box.addView(divider(act))
        box.addView(row(act, R.drawable.ic_globe, "About this page", tab.title.ifBlank { host } + "\nTap to see the domain registration details") {
            dlg.dismiss(); openUrl("https://who.is/whois/$host")
        }.root)
        box.addView(TextView(act).apply {
            text = "Server location and provider are looked up through ipwho.is."
            textSize = 12f
            setTextColor(color(act, android.R.attr.textColorSecondary))
            setPadding((22 * dp).toInt(), (10 * dp).toInt(), (22 * dp).toInt(), (16 * dp).toInt())
        })

        val scroll = ScrollView(act).apply { addView(box) }
        dlg.setContentView(scroll)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.TOP)
            setLayout((act.resources.displayMetrics.widthPixels * 0.94).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            attributes = attributes.apply { y = (24 * dp).toInt(); dimAmount = 0.5f }
            addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        scroll.setBackgroundResource(R.drawable.bg_menu)
        dlg.setCanceledOnTouchOutside(true)
        dlg.show()

        fun loadDomain() {
            for (r in listOf(datesRow, registrarRow, contactsRow)) { r.root.setOnClickListener(null); r.root.isClickable = false }
            listOf(datesRow, registrarRow, contactsRow).forEach { setSub(act, it.sub, "Looking up...") }
            Thread({
            val d = try { DomainInfo.lookup(host) } catch (_: Exception) { null }
                if (d == null) {
                    val none = "Not available (" + DomainInfo.lastError.take(80).ifBlank { "no answer" } + "). Tap to try again."
                    setSub(act, datesRow.sub, none); setSub(act, registrarRow.sub, none); setSub(act, contactsRow.sub, none)
                act.runOnUiThread { listOf(datesRow, registrarRow, contactsRow).forEach { r -> r.root.setOnClickListener { loadDomain() }; r.sub.setOnClickListener { loadDomain() } } }
                    return@Thread
                }
                fun line(label: String, v: String?) = "$label: ${v?.takeIf { it.isNotBlank() } ?: "-"}"
                setSub(act, datesRow.sub, listOf(line("Created", d.created), line("Updated", d.updated), line("Expires", d.expires)).joinToString("\n"))
                val reg = ArrayList<String>()
                reg.add(d.registrarName.ifBlank { "Not published" })
                if (d.registrarIana.isNotBlank()) reg.add("IANA ID: ${d.registrarIana}")
                if (d.registrarUrl.isNotBlank()) reg.add(d.registrarUrl)
                if (d.registrarEmail.isNotBlank()) reg.add(d.registrarEmail)
                if (d.registrarPhone.isNotBlank()) reg.add(d.registrarPhone)
                setSub(act, registrarRow.sub, reg.joinToString("\n"))
                if (d.contacts.isEmpty()) {
                    setSub(act, contactsRow.sub, "Hidden by the registry (privacy protection)")
                } else {
                    val sb = SpannableStringBuilder()
                    d.contacts.forEachIndexed { i, c ->
                        if (i > 0) sb.append("\n\n")
                        val start = sb.length
                        sb.append(c.role)
                        sb.setSpan(StyleSpan(android.graphics.Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        val who = listOf(c.name, c.org).filter { it.isNotBlank() }.distinct().joinToString(" - ")
                        if (who.isNotBlank()) sb.append("\n").append(who)
                        val place = if (c.country.isNotBlank() && c.address.contains(c.country, true)) c.address else listOf(c.address, c.country).filter { it.isNotBlank() }.joinToString(", ")
                        if (place.isNotBlank()) sb.append("\n").append(place)
                        if (c.email.isNotBlank()) sb.append("\n").append(c.email)
                        if (c.phone.isNotBlank()) sb.append("\n").append(c.phone)
                    }
                    setSub(act, contactsRow.sub, sb)
                }
            }, "site-domain").apply { isDaemon = true; start() }
        }
        if (showDomain) loadDomain()

        Thread({
            try {
                val addrs = DnsManager.lookup(host)
                val ip = addrs.firstOrNull()?.hostAddress
                if (ip == null) { setSub(act, ipRow.sub, "Not found"); setSub(act, geoRow.sub, "Unknown"); return@Thread }
                setSub(act, ipRow.sub, addrs.mapNotNull { it.hostAddress }.distinct().take(4).joinToString("\n"))
                val client = Http.base.newBuilder().callTimeout(6, TimeUnit.SECONDS).build()
                client.newCall(Request.Builder().url("https://ipwho.is/$ip").build()).execute().use { r ->
                    val j = JSONObject(r.body?.string() ?: "{}")
                    if (!j.optBoolean("success", false)) { setSub(act, geoRow.sub, "Could not be looked up"); return@use }
                    val place = listOf(j.optString("city"), j.optString("region"), j.optString("country")).filter { it.isNotBlank() }.joinToString(", ")
                    val c = j.optJSONObject("connection")
                    val prov = c?.optString("org")?.takeIf { it.isNotBlank() } ?: c?.optString("isp")
                    val asn = c?.optInt("asn", 0) ?: 0
                    setSub(act, geoRow.sub, place + (if (!prov.isNullOrBlank()) "\n$prov" else "") + (if (asn > 0) " (AS$asn)" else ""))
                }
            } catch (_: Exception) {
                setSub(act, ipRow.sub, "Not available (offline?)")
                setSub(act, geoRow.sub, "Not available (offline?)")
            }
        }, "site-info").apply { isDaemon = true; start() }
    }
}
