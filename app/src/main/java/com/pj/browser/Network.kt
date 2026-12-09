package com.pj.browser

import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** Custom DNS: plain UDP DNS server (e.g. 8.8.8.8) or DNS-over-HTTPS (JSON API URL). */
object DnsManager {
    private class Entry(val addrs: List<InetAddress>, val expires: Long)

    private val cache = ConcurrentHashMap<String, Entry>()
    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build()
    }

    fun active(): Boolean = Prefs.dnsEnabled && Prefs.dnsServer.isNotEmpty()

    val okDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = this@DnsManager.lookup(hostname)
    }

    fun lookup(host: String): List<InetAddress> {
        if (!active() || host.contains(':') || Regex("^[0-9.]+$").matches(host)) return Dns.SYSTEM.lookup(host)
        val server = Prefs.dnsServer
        val key = "$server|$host"
        cache[key]?.let { if (it.expires > System.currentTimeMillis()) return it.addrs }
        val result = try {
            if (server.startsWith("https://")) doh(server, host) else udp(server, host)
        } catch (_: Exception) {
            emptyList()
        }
        if (result.isEmpty()) return Dns.SYSTEM.lookup(host)
        cache[key] = Entry(result, System.currentTimeMillis() + 300_000)
        return result
    }

    fun clearCache() = cache.clear()

    private val dnsPool = java.util.concurrent.Executors.newCachedThreadPool()

    private fun dohType(base: String, host: String, type: String): List<InetAddress> {
        val out = ArrayList<InetAddress>()
        val url = base.toHttpUrl().newBuilder().addQueryParameter("name", host).addQueryParameter("type", type).build()
        val req = Request.Builder().url(url).header("Accept", "application/dns-json").build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return@use
            val arr = JSONObject(r.body?.string() ?: "{}").optJSONArray("Answer") ?: return@use
            for (i in 0 until arr.length()) {
                val a = arr.getJSONObject(i)
                val t = a.optInt("type")
                if (t == 1 || t == 28) out.add(InetAddress.getByName(a.getString("data")))
            }
        }
        return out
    }

    /** A and AAAA are asked at the same time (parallel) so a lookup costs one round trip. */
    private fun doh(base: String, host: String): List<InetAddress> =
        listOf("A", "AAAA").map { type -> dnsPool.submit<List<InetAddress>> { dohType(base, host, type) } }
            .flatMap { f -> try { f.get(6, TimeUnit.SECONDS) } catch (_: Exception) { emptyList() } }

    private fun udp(server: String, host: String): List<InetAddress> =
        intArrayOf(1, 28).map { q -> dnsPool.submit<List<InetAddress>> { udpQuery(server, host, q) } }
            .flatMap { f -> try { f.get(4, TimeUnit.SECONDS) } catch (_: Exception) { emptyList() } }

    private fun udpQuery(server: String, host: String, qtype: Int): List<InetAddress> {
        val bos = ByteArrayOutputStream()
        val d = DataOutputStream(bos)
        d.writeShort(Random.nextInt(0, 0xFFFF)); d.writeShort(0x0100)
        d.writeShort(1); d.writeShort(0); d.writeShort(0); d.writeShort(0)
        host.split('.').forEach { label -> val b = label.toByteArray(); d.writeByte(b.size); d.write(b) }
        d.writeByte(0); d.writeShort(qtype); d.writeShort(1)
        val q = bos.toByteArray()

        return DatagramSocket().use { s ->
            s.soTimeout = 3000
            s.send(DatagramPacket(q, q.size, InetAddress.getByName(server), 53))
            val buf = ByteArray(1500)
            val p = DatagramPacket(buf, buf.size)
            s.receive(p)
            parseAnswers(buf, p.length)
        }
    }

    private fun skipName(b: ByteArray, start: Int): Int {
        var pos = start
        while (pos < b.size) {
            val len = b[pos].toInt() and 0xFF
            if (len == 0) return pos + 1
            if ((len and 0xC0) == 0xC0) return pos + 2
            pos += len + 1
        }
        return pos
    }

    private fun parseAnswers(b: ByteArray, length: Int): List<InetAddress> {
        val out = ArrayList<InetAddress>()
        val qd = ((b[4].toInt() and 0xFF) shl 8) or (b[5].toInt() and 0xFF)
        val an = ((b[6].toInt() and 0xFF) shl 8) or (b[7].toInt() and 0xFF)
        var pos = 12
        repeat(qd) { pos = skipName(b, pos) + 4 }
        repeat(an) {
            if (pos >= length) return out
            pos = skipName(b, pos)
            val type = ((b[pos].toInt() and 0xFF) shl 8) or (b[pos + 1].toInt() and 0xFF)
            val rdlen = ((b[pos + 8].toInt() and 0xFF) shl 8) or (b[pos + 9].toInt() and 0xFF)
            pos += 10
            if ((type == 1 && rdlen == 4) || (type == 28 && rdlen == 16)) {
                out.add(InetAddress.getByAddress(b.copyOfRange(pos, pos + rdlen)))
            }
            pos += rdlen
        }
        return out
    }
}

/** User-configured HTTP / SOCKS5 proxy. */
object UserProxy {
    fun enabled() = Prefs.proxyEnabled && Prefs.proxyHost.isNotBlank() && Prefs.proxyPort in 1..65535

    fun javaProxy(): Proxy? =
        if (!enabled()) null
        else Proxy(
            if (Prefs.proxyType == "socks5") Proxy.Type.SOCKS else Proxy.Type.HTTP,
            InetSocketAddress.createUnresolved(Prefs.proxyHost, Prefs.proxyPort)
        )

    val selector = object : ProxySelector() {
        override fun select(uri: URI?): MutableList<Proxy> = mutableListOf(javaProxy() ?: Proxy.NO_PROXY)
        override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: java.io.IOException?) {}
    }
}

/**
 * Tiny local HTTP/HTTPS(CONNECT) proxy. WebView is pointed at it so that every hostname is
 * resolved through the custom DNS server chosen in Browser Settings.
 */
object LocalProxy {
    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()

    @Synchronized
    fun start(): Int {
        server?.let { if (!it.isClosed) return it.localPort }
        val s = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        server = s
        pool.execute {
            while (!s.isClosed) {
                try {
                    val c = s.accept()
                    pool.execute { handle(c) }
                } catch (_: Exception) {
                    break
                }
            }
        }
        return s.localPort
    }

    @Synchronized
    fun stop() {
        try { server?.close() } catch (_: Exception) {}
        server = null
    }

    private fun handle(client: Socket) {
        var remote: Socket? = null
        try {
            client.tcpNoDelay = true
            val cin = BufferedInputStream(client.getInputStream(), 32 * 1024)
            val cout = client.getOutputStream()
            val requestLine = readLine(cin) ?: return
            val headers = ArrayList<String>()
            while (true) {
                val l = readLine(cin) ?: break
                if (l.isEmpty()) break
                headers.add(l)
            }
            val parts = requestLine.split(" ")
            if (parts.size < 3) return
            val method = parts[0]
            val target = parts[1]

            if (method.equals("CONNECT", true)) {
                val host = target.substringBeforeLast(':').trim('[', ']')
                val port = target.substringAfterLast(':').toIntOrNull() ?: 443
                remote = connect(host, port)
                cout.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                cout.flush()
            } else {
                val u = target.toHttpUrlOrNull() ?: return
                remote = connect(u.host, u.port)
                val path = u.encodedPath + (u.encodedQuery?.let { "?$it" } ?: "")
                val sb = StringBuilder("$method $path ${parts[2]}\r\n")
                for (h in headers) {
                    val n = h.substringBefore(':').trim().lowercase()
                    if (n == "proxy-connection" || n == "connection" || n == "keep-alive") continue
                    sb.append(h).append("\r\n")
                }
                sb.append("Connection: close\r\n\r\n")
                val rout = remote.getOutputStream()
                rout.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
                rout.flush()
            }
            val r = remote ?: return
            pool.execute {
                try { copy(cin, r.getOutputStream()) } catch (_: Exception) {}
                try { r.shutdownOutput() } catch (_: Exception) {}
            }
            try { copy(r.getInputStream(), cout) } catch (_: Exception) {}
        } catch (_: Exception) {
        } finally {
            try { client.close() } catch (_: Exception) {}
            try { remote?.close() } catch (_: Exception) {}
        }
    }

    private fun connect(host: String, port: Int): Socket {
        var last: Exception? = null
        for (a in DnsManager.lookup(host)) {
            try {
                val s = Socket()
                s.tcpNoDelay = true
                s.connect(InetSocketAddress(a, port), 15000)
                return s
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: java.io.IOException("Unknown host $host")
    }

    private fun copy(i: InputStream, o: OutputStream) {
        val buf = ByteArray(32 * 1024)
        while (true) {
            val n = i.read(buf)
            if (n < 0) break
            o.write(buf, 0, n)
        }
    }

    private fun readLine(i: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = i.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
            if (sb.length > 16384) throw java.io.IOException("Header too long")
        }
        return sb.toString()
    }
}

/** Applies DNS / proxy settings to every WebView (via the AndroidX WebKit ProxyController). */
object NetConfig {
    private var lastSig = ""

    fun apply() {
        val user = UserProxy.enabled()
        val dns = DnsManager.active()
        val sig = when {
            user -> "user:${Prefs.proxyType}:${Prefs.proxyHost}:${Prefs.proxyPort}"
            dns -> "dns:${Prefs.dnsServer}"
            else -> "none"
        }
        if (sig == lastSig) return
        lastSig = sig
        DnsManager.clearCache()
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return
        val exec = Executor { it.run() }
        try {
            if (!user && !dns) {
                ProxyController.getInstance().clearProxyOverride(exec, Runnable { })
                LocalProxy.stop()
                return
            }
            val rule = if (user) {
                (if (Prefs.proxyType == "socks5") "socks5://" else "") + "${Prefs.proxyHost}:${Prefs.proxyPort}"
            } else {
                "127.0.0.1:${LocalProxy.start()}"
            }
            if (user) LocalProxy.stop()
            ProxyController.getInstance().setProxyOverride(
                ProxyConfig.Builder().addProxyRule(rule).build(), exec, Runnable { }
            )
        } catch (_: Exception) {
            lastSig = ""
        }
    }
}


/** One shared connection pool / dispatcher for every HTTP client in the app (fewer sockets, less memory, faster reuse). */
object Http {
    val base: okhttp3.OkHttpClient by lazy {
        okhttp3.OkHttpClient.Builder()
            .connectionPool(okhttp3.ConnectionPool(8, 5, java.util.concurrent.TimeUnit.MINUTES))
            .build()
    }
}
