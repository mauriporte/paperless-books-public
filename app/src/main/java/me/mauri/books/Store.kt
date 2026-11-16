package me.mauri.books

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** A book on a shelf: a Paperless document (docId) or a file on this device (uri). */
data class Book(val key: String, val title: String, val docId: Int? = null, val uri: String? = null)

/** Server address and secrets, encrypted at rest (never in the repo). */
class Settings(ctx: Context) {
    private val p = try { open(ctx) } catch (e: Exception) { // AEADBadTagException, sometimes wrapped
        // restored or reflashed device: the file came back but its Keystore key didn't, so it can't be read.
        // Start empty (sign in again) instead of crashing.
        android.util.Log.w("PaperlessBooks", "secure settings unreadable, recreating", e)
        ctx.deleteSharedPreferences("secure")
        runCatching { java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(MasterKey.DEFAULT_MASTER_KEY_ALIAS) }
        open(ctx)
    }

    private fun open(ctx: Context) = EncryptedSharedPreferences.create(
        ctx, "secure",
        MasterKey.Builder(ctx).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    private fun str(key: String, def: String = "") = object : ReadWriteProperty<Any?, String> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = p.getString(key, def) ?: def
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: String) {
            p.edit().putString(key, value.trim()).apply()
        }
    }

    var server by str("server", "")  // away address (e.g. behind Cloudflare Access); set in Settings
    var lan by str("lan", "")       // home address, tried first; set in Settings
    var username by str("username")                          // the password is never stored, only the token Paperless returns
    var token by str("token")
    var cfCookie by str("cfCookie")  // CF_Authorization from the in-app Cloudflare sign-in (away address only)
    var tag by str("tag", "Libros")
    private var catalogsJson by str("catalogs", "[]") // online libraries the user added; logins included, hence encrypted

    var catalogs: List<Catalog>
        get() = BUILT_IN_CATALOGS + JSONArray(catalogsJson).let { a ->
            (0 until a.length()).map { a.getJSONObject(it).run { Catalog(getString("name"), getString("url"), optString("user"), optString("pass")) } }
        }
        set(v) { catalogsJson = JSONArray(v.filter { !it.builtIn }.map { JSONObject(mapOf("name" to it.name, "url" to it.url, "user" to it.user, "pass" to it.pass)) }).toString() }
}

/** Reading position, pins and the list of local files. Not secret: plain prefs. */
class Library(ctx: Context) {
    private val p = ctx.getSharedPreferences("library", Context.MODE_PRIVATE)

    // stored as "page/count": reflowable books (EPUB, DOCX...) change page count with screen size, so we rescale
    private fun read(k: String, count: Int): Int? {
        val (page, n) = p.getString(k, null)?.split('/')?.map { it.toInt() } ?: return null
        return scale(page, n, count)
    }

    fun last(key: String, count: Int) = read("last_$key", count)
    fun setLast(key: String, page: Int, count: Int) = p.edit().putString("last_$key", "$page/$count").apply()
    fun pin(key: String, count: Int) = read("pin_$key", count)
    fun setPin(key: String, page: Int?, count: Int) =
        p.edit().apply { if (page == null) remove("pin_$key") else putString("pin_$key", "$page/$count") }.apply()

    /** Where a book opens: its pinned page, else where you left it. */
    fun start(key: String, count: Int) = pin(key, count) ?: last(key, count) ?: 0

    /** night reading (light text on black pages) */
    var night: Boolean
        get() = p.getBoolean("night", false)
        set(v) = p.edit().putBoolean("night", v).apply()

    fun label(key: String): String? {
        val (page, n) = p.getString("last_$key", null)?.split('/') ?: return null
        val pinned = if (p.contains("pin_$key")) "  ★" else ""
        return "${page.toInt() + 1} / $n$pinned"
    }

    var localBooks: List<Book>
        get() = JSONArray(p.getString("local", "[]")).let { a ->
            (0 until a.length()).map { a.getJSONObject(it).run { Book(getString("key"), getString("title"), uri = getString("uri")) } }
        }
        set(v) = p.edit().putString("local", JSONArray(v.map { JSONObject(mapOf("key" to it.key, "title" to it.title, "uri" to it.uri)) }).toString()).apply()
}

fun scale(page: Int, oldCount: Int, newCount: Int): Int =
    if (oldCount == newCount || oldCount <= 1) page.coerceIn(0, maxOf(0, newCount - 1))
    else (page.toFloat() * (newCount - 1) / (oldCount - 1)).roundToInt().coerceIn(0, maxOf(0, newCount - 1))
