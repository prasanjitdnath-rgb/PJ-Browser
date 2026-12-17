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

    private val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    private val client by lazy {
        Http.base.newBuilder().dns(DnsManager.okDns)
            .followRedirects(true).followSslRedirects(true)
            .connectTimeout(5, TimeUnit.SECONDS).readTimeout(7, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    /** What went wrong the last time (shown to the user so "not available" is not a mystery). */
    @Volatile var lastError: String = ""

    fun lookup(host: String): DomainDetails? {
        lastError = ""
        for (name in registrable(host)) {
            rdap(name)?.let { return it }
            whois(name)?.let { return it }
        }
        if (lastError.isEmpty()) lastError = "no registry data found for this domain"
        return null
    }

    // ---------------------------------------------------------------- RDAP (JSON)

    @Volatile private var bootstrap: JSONArray? = null

    /** The RDAP servers of a domain ending, from IANA's list (cached while the app runs). */
    private fun rdapServers(tld: String): List<String> {
        try {
            var svc = bootstrap
            if (svc == null) {
                val req = Request.Builder().url("https://data.iana.org/rdap/dns.json").header("User-Agent", UA).build()
                client.newCall(req).execute().use { r ->
                    if (r.isSuccessful) svc = JSONObject(r.body?.string() ?: "{}").optJSONArray("services")
                }
                bootstrap = svc
            }
            val arr = svc ?: return emptyList()
            for (i in 0 until arr.length()) {
                val e = arr.optJSONArray(i) ?: continue
                val tlds = e.optJSONArray(0) ?: continue
                if ((0 until tlds.length()).any { tlds.optString(it).equals(tld, true) }) {
                    val urls = e.optJSONArray(1) ?: continue
                    return (0 until urls.length()).map { urls.optString(it) }.filter { it.startsWith("http") }.sortedByDescending { it.startsWith("https") }
                }
            }
        } catch (e: Exception) {
            lastError = "IANA list: " + (e.message ?: e.javaClass.simpleName)
        }
        return emptyList()
    }

    private fun rdap(name: String): DomainDetails? {
        val tld = name.substringAfterLast('.')
        val urls = ArrayList<String>()
        rdapServers(tld).forEach { urls.add(it.trimEnd('/') + "/domain/" + name) }
        urls.add("https://rdap.org/domain/$name") // forwards to the right registry
        for (u in urls.distinct()) {
            try {
                val req = Request.Builder().url(u).header("Accept", "application/rdap+json, application/json").header("User-Agent", UA).build()
                client.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) { lastError = "RDAP answered HTTP ${r.code}"; return@use }
                    val j = JSONObject(r.body?.string() ?: return@use)
                    parse(name, j)?.let { return it }
                }
            } catch (e: Exception) {
                lastError = "RDAP: " + (e.message ?: e.javaClass.simpleName)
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

    // ---------------------------------------------------------------- WHOIS (plain text, port 43) - for domain endings without RDAP

    private fun whoisRaw(server: String, query: String): String {
        val addr = DnsManager.lookup(server).firstOrNull() ?: throw java.io.IOException("cannot find $server")
        java.net.Socket().use { sock ->
            sock.connect(java.net.InetSocketAddress(addr, 43), 5000)
            sock.soTimeout = 7000
            sock.getOutputStream().apply { write((query + "\r\n").toByteArray()); flush() }
            val buf = java.io.ByteArrayOutputStream()
            val tmp = ByteArray(4096)
            while (buf.size() < 200_000) {
                val n = sock.getInputStream().read(tmp)
                if (n < 0) break
                buf.write(tmp, 0, n)
            }
            return buf.toString("UTF-8")
        }
    }

    private fun field(text: String, key: String): String? {
        val m = Regex("(?im)^\\s*" + Regex.escape(key) + "\\s*:\\s*(.+?)\\s*$").find(text)
        return m?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
    }

    private fun whois(name: String): DomainDetails? {
        try {
            val tld = name.substringAfterLast('.')
            val iana = whoisRaw("whois.iana.org", tld)
            val server = field(iana, "whois") ?: field(iana, "refer") ?: return null
            var text = whoisRaw(server, name)
            // thin registries (.com .net) only name the registrar; its own server has the contacts
            val deeper = field(text, "Registrar WHOIS Server")?.removePrefix("http://")?.removePrefix("https://")?.trimEnd('/')
            if (!deeper.isNullOrBlank() && !deeper.equals(server, true)) {
                try { text += "\n" + whoisRaw(deeper, name) } catch (_: Exception) {}
            }
            if (Regex("(?i)no match|not found|no data found|no entries found").containsMatchIn(text.take(300))) return null
            return parseWhois(name, text)
        } catch (e: Exception) {
            lastError = "WHOIS: " + (e.message ?: e.javaClass.simpleName)
            return null
        }
    }

    private fun firstOf(text: String, vararg keys: String): String? { for (k in keys) field(text, k)?.let { return it }; return null }

    private fun looseDate(raw: String?): String? {
        if (raw == null) return null
        fmtDate(raw)?.let { return it }
        Regex("(\\d{4})[./](\\d{2})[./](\\d{2})").find(raw)?.let { m -> return fmtDate("${m.groupValues[1]}-${m.groupValues[2]}-${m.groupValues[3]}") }
        Regex("(\\d{1,2})[-/ ]([A-Za-z]{3})[A-Za-z]*[-/ ](\\d{4})").find(raw)?.let { m ->
            val mi = MONTHS.indexOfFirst { it.equals(m.groupValues[2], true) } + 1
            if (mi > 0) return fmtDate("%s-%02d-%02d".format(m.groupValues[3], mi, m.groupValues[1].toInt()))
        }
        return null
    }

    private fun ok(s: String?): String = if (s == null || redacted(s)) "" else s

    private fun parseWhois(name: String, t: String): DomainDetails? {
        val created = looseDate(firstOf(t, "Creation Date", "Created", "Created On", "Registered On", "Domain Registration Date", "Registration Time"))
        val updated = looseDate(firstOf(t, "Updated Date", "Last Updated", "Last Modified", "Last Updated On", "Last Update"))
        val expires = looseDate(firstOf(t, "Registry Expiry Date", "Registrar Registration Expiration Date", "Expiry Date", "Expiration Date", "Expires On", "Registrar Registration Expiration"))
        val rName = ok(firstOf(t, "Registrar", "Sponsoring Registrar"))
        if (created == null && updated == null && expires == null && rName.isEmpty()) return null
        val rIana = ok(field(t, "Registrar IANA ID"))
        val rUrl = ok(field(t, "Registrar URL"))
        val rMail = ok(field(t, "Registrar Abuse Contact Email"))
        val rPhone = ok(field(t, "Registrar Abuse Contact Phone"))
        val contacts = ArrayList<DomainContact>()
        for ((prefix, label) in listOf("Registrant" to "Registrant", "Admin" to "Administrative", "Tech" to "Technical", "Billing" to "Billing")) {
            fun f(k: String) = ok(field(t, "$prefix $k"))
            val addr = listOf(f("Street"), f("City"), f("State/Province").ifEmpty { f("State") }, f("Postal Code")).filter { it.isNotEmpty() }.joinToString(", ")
            val c = DomainContact(label, f("Name"), f("Organization").ifEmpty { f("Organisation") }, f("Email"), f("Phone"), addr, f("Country"))
            if (!c.isEmpty) contacts.add(c)
        }
        val status = Regex("(?im)^\\s*(?:Domain )?Status\\s*:\\s*(\\S+)").findAll(t).map { it.groupValues[1] }.toList()
        return DomainDetails(name, created, updated, expires, rName, rIana, rUrl, rMail, rPhone, contacts, status)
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
