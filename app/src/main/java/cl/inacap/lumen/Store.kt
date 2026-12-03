package cl.inacap.lumen

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class Event(val id: String, val at: Long, val type: String, val details: String, val source: String)

internal class Store(context: Context) : SQLiteOpenHelper(context, "lumen.db", null, 1) {
    private val prefs = context.getSharedPreferences("lumen", Context.MODE_PRIVATE)
    private fun encode(v: ByteArray) = Base64.encodeToString(v, Base64.NO_WRAP)
    private fun decode(v: String) = Base64.decode(v, Base64.NO_WRAP)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE events (id TEXT PRIMARY KEY, owner TEXT NOT NULL, at INTEGER NOT NULL, type TEXT NOT NULL, details TEXT NOT NULL, source TEXT NOT NULL, sent INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX events_owner_at ON events(owner, at)")
    }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit

    fun config(uid: String) = prefs.getString("config.$uid", null)?.let(ConnectionConfig::decode)
        ?: ConnectionConfig()

    fun darkMode(): Boolean? =
        if (prefs.contains("ui.dark_mode")) prefs.getBoolean("ui.dark_mode", false) else null

    fun setDarkMode(enabled: Boolean) {
        prefs.edit().putBoolean("ui.dark_mode", enabled).apply()
    }

    @Synchronized private fun key(): SecretKey {
        val alias = "lumen.access"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return store.getKey(alias, null) as? SecretKey ?: KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore"
        ).apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
        }.generateKey()
    }

    fun token(uid: String): String? = prefs.getString("secret.$uid.device", null)?.split('.')?.let {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, decode(it[0])))
        cipher.updateAAD("$uid:device".toByteArray())
        String(cipher.doFinal(decode(it[1])), Charsets.UTF_8)
    }
    fun save(uid: String, config: ConnectionConfig, replacement: String?) {
        val editor = prefs.edit().putString("config.$uid", config.json().toString())
        val name = "secret.$uid.device"
        if (replacement != null) {
            if (replacement.isEmpty()) {
                editor.remove(name)
            } else {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key())
                cipher.updateAAD("$uid:device".toByteArray())
                editor.putString(name, encode(cipher.iv) + "." + encode(cipher.doFinal(replacement.toByteArray())))
            }
        }
        check(editor.commit())
    }

    fun record(uid: String, type: String, details: String, source: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.insertOrThrow("events", null, ContentValues().apply {
                put("id", UUID.randomUUID().toString())
                put("owner", uid)
                put("at", System.currentTimeMillis())
                put("type", type)
                put("details", details)
                put("source", source)
                put("sent", 0)
            })
            db.execSQL("DELETE FROM events WHERE owner=? AND id IN (SELECT id FROM events WHERE owner=? ORDER BY sent ASC, at DESC, rowid DESC LIMIT -1 OFFSET 3000)", arrayOf(uid, uid))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun history(uid: String, pending: Boolean = false, limit: Int = 200): List<Event> {
        val where = if (pending) "owner=? AND sent=0" else "owner=?"
        val order = if (pending) "at ASC, rowid ASC" else "at DESC, rowid DESC"
        return readableDatabase.query("events", arrayOf("id", "at", "type", "details", "source"),
            where, arrayOf(uid), null, null, order, limit.toString()).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(Event(cursor.getString(0), cursor.getLong(1), cursor.getString(2),
                        cursor.getString(3), cursor.getString(4)))
                }
            }
        }
    }

    fun markSent(uid: String, events: List<Event>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (event in events) {
                db.execSQL("UPDATE events SET sent=1 WHERE owner=? AND id=?", arrayOf(uid, event.id))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }
}

internal class LumenRepository(private val store: Store, private val cloud: FirebaseGateway?) {
    fun device(config: ConnectionConfig, token: String?): LightDevice =
        if (config.simulated) Simulator(config.max) else ArduinoApi(config, token)

    suspend fun uploadPending(uid: String): Int {
        val pending = withContext(Dispatchers.IO) { store.history(uid, pending = true, limit = 24) }
        if (pending.isEmpty()) return 0
        checkNotNull(cloud).upload(uid, pending)
        withContext(Dispatchers.IO) { store.markSent(uid, pending) }
        return pending.size
    }

    suspend fun remoteHistory(uid: String) = checkNotNull(cloud).history(uid)
}
