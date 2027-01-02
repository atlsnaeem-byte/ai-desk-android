package pk.aidesk.app.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class LogLine(val t: Long, val level: String, val msg: String)

class Store(ctx: Context) : JsonStore {
    private val app = ctx.applicationContext
    private val prefs = app.getSharedPreferences("aidesk", Context.MODE_PRIVATE)
    private val dir = app.filesDir

    /** paper | live */
    var mode: String
        get() = prefs.getString("mode", "paper") ?: "paper"
        set(v) { prefs.edit().putString("mode", v).commit() }

    var setupDone: Boolean
        get() = prefs.getBoolean("setupDone", false)
        set(v) = prefs.edit().putBoolean("setupDone", v).apply()

    // ---- API keys (AES-GCM with a key that never leaves the Android Keystore)
    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry("aidesk_keys", null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder("aidesk_keys", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return g.generateKey()
    }

    private fun encrypt(s: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, secretKey())
        return Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(c.doFinal(s.toByteArray()), Base64.NO_WRAP)
    }

    private fun decrypt(s: String): String? = runCatching {
        val (iv, ct) = s.split(":")
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        String(c.doFinal(Base64.decode(ct, Base64.NO_WRAP)))
    }.getOrNull()

    /** mode "live" or "testnet" -> (key, secret) */
    fun keys(mode: String): Pair<String, String>? {
        val k = prefs.getString("k_$mode", null)?.let { decrypt(it) } ?: return null
        val s = prefs.getString("s_$mode", null)?.let { decrypt(it) } ?: return null
        return k to s
    }

    fun saveKeys(mode: String, key: String, secret: String) {
        prefs.edit().putString("k_$mode", encrypt(key.trim())).putString("s_$mode", encrypt(secret.trim())).apply()
    }

    fun clearKeys(mode: String) = prefs.edit().remove("k_$mode").remove("s_$mode").apply()

    fun keyHint(mode: String): String? = keys(mode)?.first?.let { if (it.length > 8) it.take(4) + "..." + it.takeLast(4) else "set" }

    // ---- files
    private fun read(name: String): String? = File(dir, name).takeIf { it.exists() }?.readText()
    private fun write(name: String, s: String) {
        val tmp = File(dir, "$name.tmp"); tmp.writeText(s); tmp.renameTo(File(dir, name))
    }

    // ---- generic JSON files (bots)
    @Synchronized override fun readObj(name: String): JSONObject? = read(name)?.let { runCatching { JSONObject(it) }.getOrNull() }
    @Synchronized override fun writeObj(name: String, o: JSONObject) = write(name, o.toString())
    @Synchronized override fun readArr(name: String): JSONArray? = read(name)?.let { runCatching { JSONArray(it) }.getOrNull() }
    @Synchronized override fun writeArr(name: String, a: JSONArray) = write(name, a.toString())

    // ---- status + log
    var lastError: String?
        get() = prefs.getString("lastError", null)
        set(v) = prefs.edit().putString("lastError", v).apply()

    @Synchronized override fun log(level: String, msg: String) {
        val a = read("log.json")?.let { runCatching { JSONArray(it) }.getOrNull() } ?: JSONArray()
        a.put(JSONObject().put("t", System.currentTimeMillis()).put("level", level).put("msg", msg))
        val start = maxOf(0, a.length() - 300)
        write("log.json", JSONArray((start until a.length()).map { a.get(it) }).toString())
    }

    @Synchronized fun logs(): List<LogLine> = read("log.json")?.let { s ->
        runCatching { JSONArray(s).let { a -> (0 until a.length()).map { a.getJSONObject(it).let { o -> LogLine(o.getLong("t"), o.getString("level"), o.getString("msg")) } } } }.getOrNull()
    }?.reversed() ?: emptyList()
}
