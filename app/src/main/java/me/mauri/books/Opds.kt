package me.mauri.books

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Xml
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** An online library (OPDS catalog). [user]/[pass]: optional basic auth for private catalogs. */
data class Catalog(val name: String, val url: String, val user: String = "", val pass: String = "", val builtIn: Boolean = false)

data class Download(val url: String, val type: String, val title: String)
data class Entry(val title: String, val author: String, val summary: String, val cover: String?, val nav: String?, val downloads: List<Download>)
data class Feed(val title: String, val entries: List<Entry>, val next: String?, val search: String?)

/** Free, legal catalogs checked on 13/11/2026. Standard Ebooks' full OPDS needs a Patrons Circle login; its new-releases feed is open. */
val BUILT_IN_CATALOGS = listOf(
    Catalog("Project Gutenberg", "https://www.gutenberg.org/ebooks.opds/", builtIn = true),
    Catalog("Standard Ebooks: new releases", "https://standardebooks.org/feeds/atom/new-releases", builtIn = true),
)

/** Formats the reader opens, best first, with the file extension each is saved under. */
private val READABLE = linkedMapOf(
    "application/epub+zip" to "epub", "application/pdf" to "pdf",
    "application/x-mobi8-ebook" to "azw3", "application/vnd.amazon.ebook" to "azw3", "application/x-mobipocket-ebook" to "mobi",
    "application/x-fictionbook+xml" to "fb2", "application/x-zip-compressed-fb2" to "fb2.zip",
    "application/vnd.comicbook+zip" to "cbz", "application/x-cbz" to "cbz", "application/vnd.comicbook-rar" to "cbr", "application/x-cbr" to "cbr",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx", "application/vnd.oasis.opendocument.text" to "odt",
    "application/rtf" to "rtf", "text/rtf" to "rtf", "application/msword" to "doc",
    "text/html" to "html", "application/xhtml+xml" to "html", "text/plain" to "txt",
)
/** Extensions the reader opens, for links served with a generic type (application/octet-stream). */
private val READABLE_EXT = listOf("epub", "pdf", "azw3", "azw", "mobi", "prc", "fb2", "cbz", "cbr", "docx", "odt", "rtf", "doc", "html", "htm", "txt")

internal fun extOf(d: Download): String? = READABLE[d.type]
    ?: d.url.substringBefore('?').substringAfterLast('/').lowercase().let { f -> READABLE_EXT.firstOrNull { f.endsWith(".$it") } }

/** Blocking OPDS 1.2 (Atom) + 2.0 (JSON) client. Call from Dispatchers.IO. */
class Opds(private val cache: File) {

    private fun open(url: String, cat: Catalog): HttpURLConnection {
        var u = URL(url)
        repeat(6) {
            val c = u.openConnection() as HttpURLConnection
            c.connectTimeout = 15_000
            c.readTimeout = 60_000
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", "PaperlessBooks/1.0 (Android; OPDS)")
            // credentials only go to the catalog's own host, never to download mirrors
            if (cat.user.isNotBlank() && u.host == URL(cat.url).host) {
                val auth = Base64.encodeToString("${cat.user}:${cat.pass}".toByteArray(), Base64.NO_WRAP)
                c.setRequestProperty("Authorization", "Basic $auth")
            }
            val code = c.responseCode
            if (code in 300..399) { u = URL(u, c.getHeaderField("Location")); c.disconnect(); return@repeat }
            if (code == 401) { c.disconnect(); throw IOException("${cat.name} needs a login (add the library again with username and password).") }
            if (code !in 200..299) { c.disconnect(); throw IOException(t("HTTP $code from ${u.host}", "HTTP $code de ${u.host}")) }
            return c
        }
        throw IOException(t("Too many redirects from ", "Demasiadas redirecciones desde ") + url)
    }

    private fun text(url: String, cat: Catalog) = open(url, cat).let { c -> try { c.inputStream.bufferedReader().readText() } finally { c.disconnect() } }

    private fun abs(base: String, href: String?) = href?.takeIf { it.isNotBlank() }?.let { if (it.startsWith("data:")) it else URL(URL(base), it).toString() }

    fun feed(url: String, cat: Catalog): Feed {
        val body = text(url, cat)
        return if (body.trimStart().startsWith("{")) json(JSONObject(body), url) else atom(body, url)
    }

    /** Turns the feed's search link (a template, or an OpenSearch description) into a results URL. */
    fun searchUrl(search: String, terms: String, cat: Catalog): String {
        var template = search
        if ("{searchTerms}" !in template) {
            val osd = text(search, cat)
            template = Regex("<Url[^>]*>", RegexOption.IGNORE_CASE).findAll(osd).map { it.value }
                .sortedByDescending { "atom" in it || "opds" in it }
                .firstNotNullOfOrNull { Regex("template=\"([^\"]+)\"").find(it)?.groupValues?.get(1) }
                ?.replace("&amp;", "&") ?: throw IOException(t("This library has no search.", "Esta biblioteca no tiene búsqueda."))
            template = abs(search, template)!!
        }
        return template.replace("{searchTerms}", URLEncoder.encode(terms, "UTF-8")).replace(Regex("\\{[^}]*\\?\\}"), "")
    }

    private fun atom(xml: String, base: String): Feed {
        val p = Xml.newPullParser().apply { setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true); setInput(xml.reader()) }
        var feedTitle = ""
        var next: String? = null
        var search: String? = null
        val entries = mutableListOf<Entry>()
        var inEntry = false
        var inAuthor = false
        var title = ""; var author = ""; var summary = ""; var cover: String? = null; var thumb: String? = null; var nav: String? = null
        var downloads = mutableListOf<Download>()
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> when (p.name) {
                    "entry" -> { inEntry = true; title = ""; author = ""; summary = ""; cover = null; thumb = null; nav = null; downloads = mutableListOf() }
                    "author" -> inAuthor = true
                    "thumbnail" -> if (inEntry && thumb == null) thumb = abs(base, p.getAttributeValue(null, "url")) // media:thumbnail (Standard Ebooks)
                    "name" -> if (inEntry && inAuthor && author.isEmpty()) author = allText(p)
                    "title" -> if (inEntry) title = allText(p) else if (feedTitle.isEmpty()) feedTitle = allText(p)
                    "summary", "content" -> if (inEntry && summary.isEmpty()) summary = allText(p) else allText(p)
                    "link" -> {
                        val rel = p.getAttributeValue(null, "rel").orEmpty()
                        val type = p.getAttributeValue(null, "type").orEmpty()
                        val href = abs(base, p.getAttributeValue(null, "href"))
                        if (!inEntry) {
                            if (rel == "next") next = href
                            if (rel == "search" && (search == null || "{searchTerms}" in href.orEmpty())) search = href
                        } else when {
                            rel.startsWith("http://opds-spec.org/acquisition") || rel == "enclosure" ->
                                if (href != null) downloads += Download(href, type.substringBefore(';'), p.getAttributeValue(null, "title").orEmpty())
                            rel == "http://opds-spec.org/image" || rel == "http://opds-spec.org/cover" -> cover = href
                            rel == "http://opds-spec.org/image/thumbnail" || rel == "http://opds-spec.org/thumbnail" -> thumb = href
                            nav == null && rel != "related" && rel != "alternate" && ("opds-catalog" in type || "atom+xml" in type) -> nav = href
                        }
                    }
                }
                XmlPullParser.END_TAG -> when (p.name) {
                    "author" -> inAuthor = false
                    "entry" -> { inEntry = false; entries += Entry(title, author, summary, thumb ?: cover, nav, downloads) }
                }
            }
        }
        return Feed(feedTitle, entries, next, search)
    }

    /** All text inside the current element, nested XHTML included (Gutenberg's summaries are XHTML). */
    private fun allText(p: XmlPullParser): String {
        val sb = StringBuilder()
        var depth = 1
        while (depth > 0) when (p.next()) {
            XmlPullParser.START_TAG -> depth++
            XmlPullParser.END_TAG -> { depth--; sb.append(' ') }
            XmlPullParser.TEXT -> sb.append(p.text)
            XmlPullParser.END_DOCUMENT -> depth = 0
        }
        return sb.toString().replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
    }

    private fun json(j: JSONObject, base: String): Feed {
        val entries = mutableListOf<Entry>()
        fun links(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }
        fun nav(a: JSONArray?) = links(a).forEach { entries += Entry(it.optString("title"), "", "", null, abs(base, it.optString("href")), emptyList()) }
        fun pubs(a: JSONArray?) = links(a).forEach { pub ->
            val m = pub.optJSONObject("metadata") ?: JSONObject()
            val author = when (val a = m.opt("author")) {
                is String -> a
                is JSONObject -> a.optString("name")
                is JSONArray -> (0 until a.length()).joinToString(", ") { a.optJSONObject(it)?.optString("name") ?: a.optString(it) }
                else -> ""
            }
            val ls = links(pub.optJSONArray("links"))
            val dl = ls.filter { it.optString("rel").startsWith("http://opds-spec.org/acquisition") }
                .map { Download(abs(base, it.optString("href"))!!, it.optString("type").substringBefore(';'), it.optString("title")) }
            val img = links(pub.optJSONArray("images")).firstOrNull()?.optString("href")
            val self = ls.firstOrNull { it.optString("rel") == "self" || "opds" in it.optString("type") }?.optString("href")
            entries += Entry(m.optString("title"), author, m.optString("description").replace(Regex("<[^>]+>"), " ").trim(), abs(base, img),
                if (dl.isEmpty()) abs(base, self) else null, dl)
        }
        nav(j.optJSONArray("navigation"))
        pubs(j.optJSONArray("publications"))
        links(j.optJSONArray("groups")).forEach { g -> nav(g.optJSONArray("navigation")); pubs(g.optJSONArray("publications")) }
        val fl = links(j.optJSONArray("links"))
        return Feed(j.optJSONObject("metadata")?.optString("title").orEmpty(), entries,
            abs(base, fl.firstOrNull { it.optString("rel") == "next" }?.optString("href")),
            abs(base, fl.firstOrNull { it.optString("rel") == "search" }?.optString("href")))
    }

    fun cover(url: String, cat: Catalog): Bitmap? {
        if (url.startsWith("data:")) return Base64.decode(url.substringAfter(","), Base64.DEFAULT).let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        val f = File(cache, "opds-covers/${url.hashCode().toUInt()}")
        if (!f.exists()) {
            f.parentFile?.mkdirs()
            val c = open(url, cat)
            try { c.inputStream.use { i -> f.outputStream().use { i.copyTo(it) } } } finally { c.disconnect() }
        }
        return BitmapFactory.decodeFile(f.path)
    }

    /** The best format the reader can open: EPUB (with images if offered), then PDF, Kindle, FB2, comics, Office, HTML, text. */
    fun best(e: Entry): Download? = READABLE.values.distinct().firstNotNullOfOrNull { x ->
        e.downloads.filter { extOf(it) == x }.let { d -> d.firstOrNull { "no images" !in it.title.lowercase() } ?: d.firstOrNull() }
    } ?: e.downloads.firstOrNull { extOf(it) != null }

    fun download(d: Download, cat: Catalog, title: String, dir: File): File {
        val ext = extOf(d) ?: "txt"
        val safe = title.replace(Regex("[^\\p{L}\\p{N} ._-]"), "").trim().take(80).ifEmpty { "book" }
        val f = File(dir, "$safe.$ext")
        dir.mkdirs()
        val tmp = File(f.path + ".part")
        val c = open(d.url, cat)
        try { c.inputStream.use { i -> tmp.outputStream().use { i.copyTo(it) } } } finally { c.disconnect() }
        if (!tmp.renameTo(f)) throw IOException(t("Could not save ", "No se pudo guardar ") + f)
        return f
    }
}
