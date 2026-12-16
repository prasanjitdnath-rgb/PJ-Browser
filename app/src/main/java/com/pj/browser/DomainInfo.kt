package com.pj.browser

import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** One contact of a domain (registrant, admin, tech, abuse). Empty fields were not published (privacy / redacted by the registry). */
class DomainContact(
    val role: String, val name: String, val org: String, val email: String,
    val phone: String, val address: String, val country: String
) {
    val isEmpty get() = name.isEmpty() && org.isEmpty() && email.isEmpty() && phone.isEmpty() && address.isEmpty() && country.isEmpty()
}

class DomainDetails(
    val domain: String,
    val created: String?, val updated: String?, val expires: String?,   // DD-MMM-YY
    val registrarName: String, val registrarIana: String, val registrarUrl: String,
    val registrarEmail: String, val registrarPhone: String,
    val contacts: List<DomainContact>,
    val status: List<String>
)

/**
 * Domain registration data (who owns / registered the site) from RDAP, the modern, JSON version of WHOIS. rdap.org forwards
 * the question to the registry that is responsible for the domain ending (.com, .in, .org ...).
 */
object DomainInfo {
    private val SECOND_LEVEL = setOf("co", "com", "org", "net", "gov", "edu", "ac", "or", "ne", "go", "nic", "res", "gen", "firm", "ind", "mil", "sch", "info", "biz", "web", "ltd", "plc", "me", "mod")
    private val MONTHS = arrayOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    /** The name that can be registered: "m.news.example.co.in" -> "example.co.in" (best guess without a public-suffix list). */
    fun registrable(host: String): List<String> {
        val h = host.lowercase().trim('.')
        if (Regex("^[0-9.]+$").matches(h) || h.contains(':')) return emptyList()
        val parts = h.split('.')
        if (parts.size <= 2) return listOf(h)
        val last = parts.last()
        val second = parts[parts.size - 2]
        val three = parts.takeLast(3).joinToString(".")
        val two = parts.takeLast(2).joinToString(".")
        return if (last.length == 2 && second in SECOND_LEVEL) listOf(three, two) else listOf(two, three)
    }

    /** "2020-03-05T10:20:30Z" -> "05-Mar-20" */
    fun fmtDate(iso: String?): String? {
        val m = Regex("^(\\d{4})-(\\d{2})-(\\d{2})").find(iso ?: return null) ?: return null
        val (y, mo, d) = m.destructured
        val mi = mo.toIntOrNull() ?: return null
        if (mi !in 1..12) return null
        return "$d-${MONTHS[mi - 1]}-${y.takeLast(2)}"
    }

    fun lookup(host: String): DomainDetails? {
        val client = Http.base.newBuilder()
            .dns(DnsManager.okDns)
            .followRedirects(true).followSslRedirects(true)
            .callTimeout(9, TimeUnit.SECONDS)
            .build()
        for (name in registrable(host)) {
            try {
                val req = Request.Builder().url("https://rdap.org/domain/$name").header("Accept", "application/rdap+json, application/json").build()
                client.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) return@use
                    val j = JSONObject(r.body?.string() ?: return@use)
                    parse(name, j)?.let { return it }
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun parse(name: String, j: JSONObject): DomainDetails? {
        if (j.optString("objectClassName") != "domain") return null
        var created: String? = null
        var updated: String? = null
        var expires: String? = null
        j.optJSONArray("events")?.let { ev ->
            for (i in 0 until ev.length()) {
                val e = ev.optJSONObject(i) ?: continue
                val date = fmtDate(e.optString("eventDate"))
                when (e.optString("eventAction").lowercase()) {
                    "registration" -> created = created ?: date
                    "last changed" -> updated = updated ?: date
                    "expiration" -> expires = expires ?: date
                }
            }
        }
        var rName = ""; var rIana = ""; var rUrl = ""; var rMail = ""; var rPhone = ""
        val contacts = ArrayList<DomainContact>()
        fun walk(arr: JSONArray?) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val ent = arr.optJSONObject(i) ?: continue
                val roles = ent.optJSONArray("roles")?.let { a -> (0 until a.length()).map { a.optString(it).lowercase() } } ?: emptyList()
                val v = vcard(ent.optJSONArray("vcardArray"))
                if ("registrar" in roles) {
                    if (rName.isEmpty()) rName = v.org.ifEmpty { v.name }
                    ent.optJSONArray("publicIds")?.let { p ->
                        for (k in 0 until p.length()) {
                            val id = p.optJSONObject(k) ?: continue
                            if (id.optString("type").contains("IANA", true) && rIana.isEmpty()) rIana = id.optString("identifier")
                        }
                    }
                    if (rUrl.isEmpty()) rUrl = v.url.ifEmpty {
                        ent.optJSONArray("links")?.let { l -> (0 until l.length()).map { l.optJSONObject(it) }.firstOrNull { it?.optString("rel") == "about" || it?.optString("rel") == "related" }?.optString("href") } ?: ""
                    }
                    if (rMail.isEmpty()) rMail = v.email
                    if (rPhone.isEmpty()) rPhone = v.phone
                    walk(ent.optJSONArray("entities")) // the registrar's abuse contact sits inside the registrar
                }
                for (role in roles) {
                    val label = when (role) {
                        "registrant" -> "Registrant"; "administrative" -> "Administrative"; "technical" -> "Technical"
                        "abuse" -> "Abuse"; "billing" -> "Billing"; else -> null
                    } ?: continue
                    val c = DomainContact(label, v.name, v.org, v.email, v.phone, v.address, v.country)
                    if (!c.isEmpty) contacts.add(c)
                }
            }
        }
        walk(j.optJSONArray("entities"))
        val status = j.optJSONArray("status")?.let { s -> (0 until s.length()).map { s.optString(it) } } ?: emptyList()
        val order = listOf("Registrant", "Administrative", "Technical", "Billing", "Abuse")
        return DomainDetails(
            name, created, updated, expires, rName, rIana, rUrl, rMail, rPhone,
            contacts.sortedBy { order.indexOf(it.role) }, status
        )
    }

    private class V(val name: String, val org: String, val email: String, val phone: String, val address: String, val country: String, val url: String)

    private fun redacted(s: String) = s.isBlank() || s.contains("redacted", true) || s.contains("not disclosed", true) || s.contains("data protected", true) || s.contains("withheld", true)

    private fun vcard(arr: JSONArray?): V {
        var name = ""; var org = ""; var email = ""; var phone = ""; var adr = ""; var country = ""; var url = ""
        val props = arr?.optJSONArray(1)
        if (props != null) for (i in 0 until props.length()) {
            val p = props.optJSONArray(i) ?: continue
            val key = p.optString(0).lowercase()
            val value = p.opt(3)
            val text = if (value is JSONArray) (0 until value.length()).map { value.optString(it) }.filter { it.isNotBlank() }.joinToString(", ") else (value?.toString() ?: "")
            when (key) {
                "fn" -> name = text
                "org" -> org = text
                "email" -> email = text
                "tel" -> if (phone.isEmpty()) phone = text.removePrefix("tel:")
                "url" -> if (url.isEmpty()) url = text
                "adr" -> {
                    val label = p.optJSONObject(1)?.optString("label")?.replace("\n", ", ")?.trim().orEmpty()
                    adr = if (label.isNotEmpty()) label else text
                    if (value is JSONArray && value.length() >= 7) country = value.optString(6)
                }
            }
        }
        // data hidden by the registry ("REDACTED FOR PRIVACY") is not shown as if it were real
        return V(
            name.takeUnless { redacted(it) } ?: "", org.takeUnless { redacted(it) } ?: "", email.takeUnless { redacted(it) } ?: "",
            phone.takeUnless { redacted(it) } ?: "", adr.takeUnless { redacted(it) } ?: "", country.takeUnless { redacted(it) } ?: "", url
        )
    }
}
