package me.mauri.books

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * The A.R.T. accent (same spec as the launchers): this device's override, else the master overlay's "accent"
 * (shared by every device), else [ORANGE]. Reading and writing the master needs overlay.master + overlay.token
 * in local.properties (git-ignored); without them only "This device only" and the orange are offered.
 */
object AccentStore {
    const val ORANGE = 0xFFE8650A.toInt()
    val SWATCHES = listOf(0xFFE8650A, 0xFFE53935, 0xFFD81B60, 0xFF8E24AA, 0xFF5E35B1, 0xFF1E88E5, 0xFF039BE5, 0xFF00ACC1,
        0xFF00897B, 0xFF43A047, 0xFF7CB342, 0xFFFDD835, 0xFFFFB300, 0xFF6D4C41, 0xFF757575).map { it.toInt() }

    /** Compose state: every screen reading [Accent] recomposes when it changes. */
    var color by mutableStateOf(Color(ORANGE))
        private set

    private var prefs: SharedPreferences? = null
    val canShare get() = BuildConfig.OVERLAY_MASTER.isNotEmpty() && BuildConfig.OVERLAY_TOKEN.isNotEmpty()

    /** "#RRGGBB" → opaque ARGB, anything else → null. */
    fun parse(hex: String?): Int? = hex?.trim()?.takeIf { Regex("#[0-9A-Fa-f]{6}").matches(it) }?.let { (0xFF000000 or it.substring(1).toLong(16)).toInt() }
    fun hex(c: Int) = String.format("#%06X", c and 0xFFFFFF)

    val override get() = parse(prefs?.getString("override", null))
    val shared get() = parse(prefs?.getString("shared", null))

    fun init(ctx: Context) { prefs = ctx.getSharedPreferences("accent", Context.MODE_PRIVATE); load() }
    private fun load() { color = Color(override ?: shared ?: ORANGE) }

    fun setOverride(c: Int?) { prefs?.edit()?.putString("override", c?.let(::hex))?.apply(); load() }

    /** The master's "accent" (missing/invalid = none). Network: call off the main thread. */
    fun readShared() {
        if (!canShare) return
        keepShared(JSONObject(http("GET", null)))
    }

    /** "All devices": PUT replaces the whole master, so read it, change only "accent", send the rest back as it was. */
    fun writeShared(c: Int) {
        check(canShare) { "this build has no master overlay address/token" }
        val m = JSONObject(http("GET", null)).put("accent", hex(c))
        http("PUT", m.toString())
        keepShared(m)
        setOverride(null) // this device follows what it just shared
    }

    private fun keepShared(m: JSONObject) {
        prefs?.edit()?.putString("shared", parse(m.optString("accent"))?.let(::hex))?.apply()
        load()
    }

    private fun http(method: String, body: String?): String = (URL(BuildConfig.OVERLAY_MASTER).openConnection() as HttpURLConnection).run {
        connectTimeout = 6000; readTimeout = 12000; requestMethod = method
        setRequestProperty("Authorization", "Bearer ${BuildConfig.OVERLAY_TOKEN}")
        if (body != null) { doOutput = true; setRequestProperty("Content-Type", "application/json"); outputStream.use { it.write(body.toByteArray()) } }
        try {
            if (responseCode >= 400) error("HTTP $responseCode from the master overlay")
            inputStream.bufferedReader().readText()
        } finally { disconnect() }
    }
}
