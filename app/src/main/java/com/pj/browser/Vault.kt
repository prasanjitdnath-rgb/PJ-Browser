package com.pj.browser

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.Build
import android.util.Base64
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.biometric.BiometricManager
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypted password store.
 *
 *  - Every login is one JSON record encrypted with AES-256-GCM. The key lives in the Android Keystore
 *    (hardware-backed / StrongBox when the phone has it) and can never be read out of the phone.
 *  - Site names are not stored in the clear either: rows are found through an HMAC-SHA256 of the site origin
 *    (second Keystore key), and that hash is bound into the encryption as associated data.
 *  - The database file sits in the app's no-backup folder, so it is never copied to cloud backups.
 *  - Only exact https origins are used (scheme + host + port); nothing is shared between sites.
 */
object Vault {
    private const val AES_ALIAS = "pj_vault_aes_v1"
    private const val MAC_ALIAS = "pj_vault_mac_v1"
    private const val PROVIDER = "AndroidKeyStore"

    class Cred(val id: Long, val origin: String, val user: String, val pass: String, val modified: Long)

    @Volatile var undecryptable = 0
        private set

    private var helper: SQLiteOpenHelper? = null

    // ------------------------------------------------------------------ availability / origin

    /** Passwords are only stored when the phone itself is protected by a screen lock or biometrics. */
    fun available(ctx: Context): Boolean = try {
        BiometricManager.from(ctx).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        ) == BiometricManager.BIOMETRIC_SUCCESS
    } catch (_: Exception) {
        false
    }

    /** "https://host[:port]" for secure pages, null for anything else. */
    fun originOf(u: Uri?): String? {
        if (u == null || u.scheme != "https") return null
        val host = u.host?.lowercase() ?: return null
        val port = u.port
        return if (port == -1 || port == 443) "https://$host" else "https://$host:$port"
    }

    fun originOf(url: String?): String? = try { originOf(Uri.parse(url ?: "")) } catch (_: Exception) { null }

    // ------------------------------------------------------------------ keys

    private fun keystore(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    private fun aesKey(): SecretKey {
        val ks = keystore()
        (ks.getKey(AES_ALIAS, null) as? SecretKey)?.let { return it }
        fun gen(strongBox: Boolean): SecretKey {
            val b = KeyGenParameterSpec.Builder(AES_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
            if (strongBox && Build.VERSION.SDK_INT >= 28) b.setIsStrongBoxBacked(true)
            val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
            kg.init(b.build())
            return kg.generateKey()
        }
        return try { gen(true) } catch (_: Exception) { gen(false) }
    }

    private fun macKey(): SecretKey {
        val ks = keystore()
        (ks.getKey(MAC_ALIAS, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, PROVIDER)
        kg.init(KeyGenParameterSpec.Builder(MAC_ALIAS, KeyProperties.PURPOSE_SIGN).build())
        return kg.generateKey()
    }

    private fun hashOrigin(origin: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(macKey())
        return mac.doFinal(origin.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    private fun encrypt(plain: ByteArray, aad: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, aesKey())
        c.updateAAD(aad)
        val ct = c.doFinal(plain)
        return c.iv + ct
    }

    private fun decrypt(blob: ByteArray, aad: ByteArray): ByteArray? = try {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, aesKey(), GCMParameterSpec(128, blob, 0, 12))
        c.updateAAD(aad)
        c.doFinal(blob, 12, blob.size - 12)
    } catch (_: Exception) {
        null
    }

    // ------------------------------------------------------------------ database

    private fun db(ctx: Context): SQLiteDatabase {
        var h = helper
        if (h == null) {
            val path = File(ctx.applicationContext.noBackupFilesDir, "vault.db").path
            h = object : SQLiteOpenHelper(ctx.applicationContext, path, null, 1) {
                override fun onCreate(db: SQLiteDatabase) {
                    db.execSQL("CREATE TABLE logins(id INTEGER PRIMARY KEY AUTOINCREMENT, h TEXT NOT NULL, blob BLOB NOT NULL, ts INTEGER NOT NULL)")
                    db.execSQL("CREATE INDEX logins_h ON logins(h)")
                    db.execSQL("CREATE TABLE never(h TEXT PRIMARY KEY)")
                }

                override fun onUpgrade(db: SQLiteDatabase, o: Int, n: Int) {}

                override fun onOpen(db: SQLiteDatabase) {
                    db.rawQuery("PRAGMA secure_delete=ON", null).close() // deleted passwords are overwritten, not just unlinked
                }
            }
            helper = h
        }
        return h.writableDatabase
    }

    private fun toCred(id: Long, h: String, blob: ByteArray): Cred? {
        val plain = decrypt(blob, h.toByteArray(Charsets.UTF_8))
        if (plain == null) { undecryptable++; return null }
        return try {
            val j = JSONObject(String(plain, Charsets.UTF_8))
            Cred(id, j.getString("o"), j.optString("u", ""), j.getString("p"), j.optLong("m", 0L))
        } catch (_: Exception) {
            null
        } finally {
            plain.fill(0)
        }
    }

    private fun pack(origin: String, user: String, pass: String): ByteArray {
        val j = JSONObject().put("o", origin).put("u", user).put("p", pass).put("m", System.currentTimeMillis())
        return j.toString().toByteArray(Charsets.UTF_8)
    }

    // ------------------------------------------------------------------ small secrets (API keys)

    /** Encrypts a short secret with the Keystore key; [label] is bound to the ciphertext. Returns Base64 text. */
    fun seal(plain: String, label: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, aesKey())
        c.updateAAD(label.toByteArray(Charsets.UTF_8))
        val ct = c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(c.iv + ct, Base64.NO_WRAP)
    }

    fun unseal(blob: String, label: String): String? = try {
        decrypt(Base64.decode(blob, Base64.NO_WRAP), label.toByteArray(Charsets.UTF_8))?.let { String(it, Charsets.UTF_8) }
    } catch (_: Exception) {
        null
    }

    // ------------------------------------------------------------------ public api (call off the main thread)

    fun count(ctx: Context, origin: String): Int {
        val h = hashOrigin(origin)
        db(ctx).rawQuery("SELECT COUNT(*) FROM logins WHERE h=?", arrayOf(h)).use { c -> return if (c.moveToFirst()) c.getInt(0) else 0 }
    }

    fun find(ctx: Context, origin: String): List<Cred> {
        undecryptable = 0
        val h = hashOrigin(origin)
        val out = ArrayList<Cred>()
        db(ctx).rawQuery("SELECT id, blob FROM logins WHERE h=? ORDER BY ts DESC", arrayOf(h)).use { c ->
            while (c.moveToNext()) toCred(c.getLong(0), h, c.getBlob(1))?.let { if (it.origin == origin) out.add(it) }
        }
        return out
    }

    fun all(ctx: Context): List<Cred> {
        undecryptable = 0
        val out = ArrayList<Cred>()
        db(ctx).rawQuery("SELECT id, h, blob FROM logins ORDER BY ts DESC", null).use { c ->
            while (c.moveToNext()) toCred(c.getLong(0), c.getString(1), c.getBlob(2))?.let { out.add(it) }
        }
        return out.sortedBy { it.origin }
    }

    fun save(ctx: Context, origin: String, user: String, pass: String) {
        val h = hashOrigin(origin)
        val cv = ContentValues().apply {
            put("h", h)
            put("blob", encrypt(pack(origin, user, pass), h.toByteArray(Charsets.UTF_8)))
            put("ts", System.currentTimeMillis())
        }
        db(ctx).insert("logins", null, cv)
    }

    fun update(ctx: Context, c: Cred, newUser: String, newPass: String) {
        val h = hashOrigin(c.origin)
        val cv = ContentValues().apply {
            put("blob", encrypt(pack(c.origin, newUser, newPass), h.toByteArray(Charsets.UTF_8)))
            put("ts", System.currentTimeMillis())
        }
        db(ctx).update("logins", cv, "id=?", arrayOf(c.id.toString()))
    }

    fun delete(ctx: Context, id: Long) {
        db(ctx).delete("logins", "id=?", arrayOf(id.toString()))
    }

    fun isNever(ctx: Context, origin: String): Boolean {
        db(ctx).rawQuery("SELECT 1 FROM never WHERE h=?", arrayOf(hashOrigin(origin))).use { return it.moveToFirst() }
    }

    fun never(ctx: Context, origin: String) {
        val cv = ContentValues().apply { put("h", hashOrigin(origin)) }
        db(ctx).insertWithOnConflict("never", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    }

    /** Wipes every saved login (used if the phone's lock was removed and the key is gone). */
    fun wipe(ctx: Context) {
        db(ctx).delete("logins", null, null)
        try { keystore().deleteEntry(AES_ALIAS) } catch (_: Exception) {}
    }
}
