package com.pj.browser

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Password-encrypted backup of bookmarks, 7 days of history, settings and saved logins. */
object Backup {
    private fun cipher(mode: Int, password: String, salt: ByteArray, iv: ByteArray): Cipher {
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(password.toCharArray(), salt, 200_000, 256)).encoded
        return Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)) }
    }

    private fun entries(l: List<Entry>) = JSONArray().also { a ->
        l.forEach { a.put(JSONObject().put("t", it.title).put("u", it.url).put("d", it.time)) }
    }

    fun export(ctx: Context, password: String): ByteArray {
        val week = System.currentTimeMillis() - 7L * 24 * 3600 * 1000
        val settings = JSONObject()
        Prefs.raw.all.forEach { (k, v) ->
            val type = when (v) { is Boolean -> "b"; is String -> "s"; is Int -> "i"; is Long -> "l"; is Float -> "f"; else -> null }
            if (type != null) settings.put(k, JSONObject().put("t", type).put("v", v))
        }
        val logins = JSONArray()
        Vault.all(ctx).forEach { logins.put(JSONObject().put("o", it.origin).put("u", it.user).put("p", it.pass)) }
        val json = JSONObject()
            .put("bookmarks", entries(UrlStore(ctx, "bookmarks", 5000).list()))
            .put("history", entries(UrlStore(ctx, "history", 2000).list().filter { it.time >= week }))
            .put("settings", settings)
            .put("logins", logins)
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        return salt + iv + cipher(Cipher.ENCRYPT_MODE, password, salt, iv).doFinal(json.toString().toByteArray())
    }

    /** Merges the backup into what is already here. Throws on a wrong password or damaged file. */
    fun import(ctx: Context, password: String, data: ByteArray) {
        val c = cipher(Cipher.DECRYPT_MODE, password, data.copyOfRange(0, 16), data.copyOfRange(16, 28))
        val json = JSONObject(String(c.doFinal(data, 28, data.size - 28)))

        for ((name, max) in listOf("bookmarks" to 5000, "history" to 2000)) {
            val a = json.getJSONArray(name)
            val incoming = (0 until a.length()).map { a.getJSONObject(it).let { o -> Entry(o.optString("t"), o.optString("u"), o.optLong("d")) } }
            val all = (UrlStore(ctx, name, max).list() + incoming).distinctBy { it.url }.sortedByDescending { it.time }.take(max)
            ctx.getSharedPreferences("pj_stores", Context.MODE_PRIVATE).edit().putString(name, entries(all).toString()).apply()
        }

        val settings = json.getJSONObject("settings")
        val edit = Prefs.raw.edit()
        settings.keys().forEach { k ->
            val o = settings.getJSONObject(k)
            when (o.getString("t")) {
                "b" -> edit.putBoolean(k, o.getBoolean("v"))
                "s" -> edit.putString(k, o.getString("v"))
                "i" -> edit.putInt(k, o.getInt("v"))
                "l" -> edit.putLong(k, o.getLong("v"))
                "f" -> edit.putFloat(k, o.getDouble("v").toFloat())
            }
        }
        edit.apply()

        val logins = json.getJSONArray("logins")
        for (i in 0 until logins.length()) {
            val o = logins.getJSONObject(i)
            val old = Vault.find(ctx, o.getString("o")).firstOrNull { it.user == o.getString("u") }
            if (old == null) Vault.save(ctx, o.getString("o"), o.getString("u"), o.getString("p"))
            else Vault.update(ctx, old, old.user, o.getString("p"))
        }
    }
}
