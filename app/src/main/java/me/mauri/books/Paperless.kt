package me.mauri.books

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** The away address needs the Cloudflare Access sign-in (first time, or the session expired). */
class CloudflareLogin : IOException(t("Cloudflare sign-in needed.", "Hace falta el acceso de Cloudflare."))

/** Read-only Paperless-ngx REST client (the one POST is sign-in). Blocking: call from Dispatchers.IO. */
class Paperless(private val s: Settings, private val cache: File) {

    private var base: String? = null
    private var baseAt = 0L

    /** Home address when it answers within 1.5 s, else the away one. shortcut: re-checked every minute, not on network changes. */
    private fun base(): String {
        base?.takeIf { System.currentTimeMillis() - baseAt < 60_000 }?.let { return it }
        val home = s.lan.trim().trimEnd('/')
        val b = if (home.isNotEmpty() && reachable(home)) home else s.server.trim().trimEnd('/')
        if (b.isEmpty()) throw IOException(t("No Paperless address set: add it in Settings.", "No hay dirección de Paperless: añádela en Ajustes."))
        base = b; baseAt = System.currentTimeMillis()
        return b
    }

    private fun reachable(u: String) = runCatching {
        (URL("$u/api/").openConnection() as HttpURLConnection).run {
            connectTimeout = 1500; readTimeout = 3000; instanceFollowRedirects = false
            responseCode; disconnect(); true
        }
    }.getOrDefault(false)

    /** [form]: url-encoded sign-in body (sent without the token); [send]: writes any other request body (POST). */
    private fun open(path: String, form: String? = null, send: (HttpURLConnection.() -> Unit)? = null): HttpURLConnection {
        if (form == null && s.token.isBlank()) throw IOException(t("Not signed in to Paperless: sign in from Settings.", "No has iniciado sesión en Paperless: hazlo desde Ajustes."))
        val root = base()
        val away = root != s.lan.trim().trimEnd('/')
        val c = URL(root + path).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 60_000
        c.instanceFollowRedirects = false // Cloudflare Access answers with a redirect to its login page
        if (form == null) c.setRequestProperty("Authorization", "Token ${s.token}")
        if (away && s.cfCookie.isNotBlank()) c.setRequestProperty("Cookie", "CF_Authorization=${s.cfCookie}")
        if (form != null) {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.outputStream.use { it.write(form.toByteArray()) }
        }
        if (send != null) { c.requestMethod = "POST"; c.doOutput = true; c.send() }
        val code = c.responseCode
        if (code in 300..399) {
            val loc = c.getHeaderField("Location").orEmpty()
            c.disconnect()
            if ("cloudflareaccess" in loc || "cdn-cgi/access" in loc) { s.cfCookie = ""; throw CloudflareLogin() }
            throw IOException(t("Server redirected to ", "El servidor redirigió a ") + loc)
        }
        if (code !in 200..299) {
            val body = runCatching { c.errorStream?.bufferedReader()?.readText()?.take(300) }.getOrNull().orEmpty()
            c.disconnect()
            android.util.Log.w("PaperlessBooks", "HTTP $code on $path: $body")
            if (form != null && code == 400) throw IOException(t("Paperless rejected the username or password.", "Paperless rechazó el usuario o la contraseña."))
            if (code == 401 || code == 403) throw IOException(
                if (send != null) t("Paperless refused the upload (HTTP $code): this account may not add documents.", "Paperless rechazó el envío (HTTP $code): puede que esta cuenta no pueda añadir documentos.")
                else t("Paperless refused the sign-in (HTTP $code). Sign in again from Settings.", "Paperless rechazó el inicio de sesión (HTTP $code). Vuelve a iniciar sesión desde Ajustes."))
            throw IOException(t("HTTP $code from Paperless ($path): $body", "HTTP $code de Paperless ($path): $body"))
        }
        return c
    }

    private fun json(path: String, form: String? = null) = open(path, form).let { c ->
        try { JSONObject(c.inputStream.bufferedReader().readText()) } finally { c.disconnect() }
    }

    private fun enc(v: String) = URLEncoder.encode(v, "UTF-8")

    /** Forget which address answered (after changing addresses or signing in to Cloudflare). */
    fun recheck() { base = null }

    /** Swaps username + password for the user's own API token; only the token is kept. */
    fun signIn(user: String, password: String) {
        recheck()
        s.token = json("/api/token/", "username=${enc(user)}&password=${enc(password)}").getString("token")
    }

    /** Uploads a PDF to Paperless tagged with the books tag; Paperless files it after processing (a few minutes). */
    fun upload(file: File, title: String) {
        val tag = tagId()
        val b = "----PaperlessBooks${System.nanoTime()}"
        val nl = "\r\n"
        fun field(name: String, value: String) = "--$b${nl}Content-Disposition: form-data; name=\"$name\"$nl$nl$value$nl".toByteArray()
        val fname = file.name.replace("\"", "")
        val head = field("title", title) + field("tags", tag.toString()) +
            "--$b${nl}Content-Disposition: form-data; name=\"document\"; filename=\"$fname\"${nl}Content-Type: application/pdf$nl$nl".toByteArray()
        val tail = "$nl--$b--$nl".toByteArray()
        val c = open("/api/documents/post_document/") {
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$b")
            // exact length up front: Paperless's web server may drop chunked request bodies
            setFixedLengthStreamingMode(head.size + file.length() + tail.size)
            outputStream.use { o -> o.write(head); file.inputStream().use { it.copyTo(o) }; o.write(tail) }
        }
        c.disconnect()
    }

    /** Checks address + token (+ Cloudflare). */
    fun test() { json("/api/tags/?page_size=1") }

    private fun tagId(): Int {
        val r = json("/api/tags/?name__iexact=${enc(s.tag)}").getJSONArray("results")
        if (r.length() == 0) throw IOException(t("There is no tag named \"${s.tag}\" in Paperless yet. Create it there and add it to your books (see README).", "Aún no hay ninguna etiqueta \"${s.tag}\" en Paperless. Créala allí y añádela a tus libros (ver README)."))
        return r.getJSONObject(0).getInt("id")
    }

    /** Books = documents carrying the books tag (all pages), or any document when [books] is false. */
    fun documents(books: Boolean, query: String = ""): List<Book> {
        val filter = buildString {
            if (books) append("&tags__id__all=${tagId()}")
            if (query.isNotBlank()) append("&title_content=${enc(query)}")
        }
        val out = mutableListOf<Book>()
        var page = 1
        while (true) {
            // build page URLs ourselves: "next" may carry http:// behind the Cloudflare tunnel
            val j = json("/api/documents/?ordering=title&page_size=100&page=$page$filter")
            val r = j.getJSONArray("results")
            for (i in 0 until r.length()) r.getJSONObject(i).let {
                out += Book("pl:${it.getInt("id")}", it.optString("title", t("Untitled", "Sin título")), docId = it.getInt("id"))
            }
            // shortcut: "All documents" stops at 300; use search for the rest
            if (j.isNull("next") || (!books && out.size >= 300)) return out
            page++
        }
    }

    fun thumb(id: Int): Bitmap? {
        val f = File(cache, "thumbs/$id")
        if (!f.exists()) download("/api/documents/$id/thumb/", f)
        return BitmapFactory.decodeFile(f.path)
    }

    /** The archived (OCR'd PDF) version, so Office files come back as PDF too. Cached on disk. */
    fun file(id: Int): File = File(cache, "books/$id").also { if (!it.exists()) download("/api/documents/$id/download/", it) }

    private fun download(path: String, to: File) {
        to.parentFile?.mkdirs()
        val tmp = File(to.path + ".part")
        val c = open(path)
        try { c.inputStream.use { i -> tmp.outputStream().use { i.copyTo(it) } } } finally { c.disconnect() }
        if (!tmp.renameTo(to)) throw IOException(t("Could not save ", "No se pudo guardar ") + to)
    }
}
