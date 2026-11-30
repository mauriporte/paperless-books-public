package me.mauri.books

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.text.Html
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spannable
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.ImageSpan
import android.util.Xml
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.URLDecoder
import java.util.concurrent.Executors
import java.util.zip.ZipFile
import kotlin.math.min

/** One thread for all page work: PdfRenderer must not be used concurrently. */
val pageWorker = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

const val PAPER = 0xFFF4ECD8.toInt()
private const val INK = 0xFF2B2118.toInt()
const val NIGHT_PAPER = 0xFF111111.toInt()
private const val NIGHT_INK = 0xFFDCD6CA.toInt()

/** Anything the reader can show page by page. */
interface PageSource : Closeable {
    /** width/height of a page; null = reflowable text that fills whatever space it gets */
    val aspect: Float?
    val reflowable get() = aspect == null
    /** lays the book out for pages of w×h pixels and returns the page count (runs on [pageWorker]) */
    fun prepare(w: Int, h: Int): Int
    /** [night]: light text on black; pictures always keep their real colors */
    fun render(i: Int, w: Int, h: Int, night: Boolean): Bitmap
}

suspend fun PageSource.prepareAsync(w: Int, h: Int) = withContext(pageWorker) { prepare(w, h) }
suspend fun PageSource.renderAsync(i: Int, w: Int, h: Int, night: Boolean) = withContext(pageWorker) { render(i, w, h, night) }

class PdfSource(file: File) : PageSource {
    private val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val r = PdfRenderer(fd)
    override val aspect = r.openPage(0).use { it.width.toFloat() / it.height }
    override fun prepare(w: Int, h: Int) = r.pageCount
    override fun render(i: Int, w: Int, h: Int, night: Boolean): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
        b.eraseColor(Color.WHITE)
        r.openPage(i).use { it.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
        if (night) IntArray(w * h).let { px -> b.getPixels(px, 0, w, 0, 0, w, h); nightPixels(px, w, h); b.setPixels(px, 0, w, 0, 0, w, h) }
    }
    override fun close() { r.close(); fd.close() }
}

/** Reflowable text (EPUB, DOCX, ODT, FB2, HTML, TXT) paginated with StaticLayout. Chapters start on a new page. */
class TextSource(internal val text: CharSequence, internal val chapters: IntArray) : PageSource {
    override val aspect: Float? = null
    override fun close() {}

    class Paged(val w: Int, val h: Int, val layout: StaticLayout, val starts: IntArray, val margin: Float, val paint: TextPaint)
    private var paged: Paged? = null

    fun paginate(w: Int, h: Int, textSize: Float = maxOf((w * 0.84f) / 34f, 18 * Resources.getSystem().displayMetrics.scaledDensity)): Paged {
        val margin = w * 0.08f
        val cw = (w - 2 * margin).toInt()
        val ch = h - 2.6f * margin
        (text as? Spanned)?.getSpans(0, text.length, ImageSpan::class.java)?.forEach { s ->
            val d = s.drawable
            val k = min(min(cw.toFloat() / d.intrinsicWidth, ch * 0.7f / d.intrinsicHeight), 2f) // 1.3 line spacing also stretches the picture's line
            d.setBounds(0, 0, (d.intrinsicWidth * k).toInt(), (d.intrinsicHeight * k).toInt())
        }
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = INK; this.textSize = textSize; typeface = Typeface.SERIF }
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, cw)
            .setLineSpacing(0f, 1.3f).setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NORMAL).build()
        val breakLines = chapters.map { layout.getLineForOffset(it) }.toHashSet()
        val starts = mutableListOf(0)
        var start = 0
        while (true) {
            var end = start
            while (end < layout.lineCount && layout.getLineBottom(end) - layout.getLineTop(start) <= ch) {
                if (end > start && end in breakLines) break
                end++
            }
            if (end == start) end++ // a single line taller than the page gets a page of its own
            if (end >= layout.lineCount) break
            starts += end
            start = end
        }
        return Paged(w, h, layout, starts.toIntArray(), margin, paint)
    }

    override fun prepare(w: Int, h: Int): Int {
        if (paged?.w != w || paged?.h != h) paged = paginate(w, h)
        return paged!!.starts.size
    }

    override fun render(i: Int, w: Int, h: Int, night: Boolean): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
            val p = paged!!
            // zoomed in: same layout, drawn bigger for a sharp page
            draw(p, i, Canvas(it).apply { scale(w.toFloat() / p.w, h.toFloat() / p.h) }, night)
        }

    fun draw(p: Paged, i: Int, c: Canvas, night: Boolean = false) {
        c.drawColor(if (night) NIGHT_PAPER else PAPER)
        p.paint.color = if (night) NIGHT_INK else INK // text only: images in the book are drawn as they are
        p.paint.linkColor = p.paint.color // links (tables of contents) draw in linkColor, which defaults to transparent
        val l = p.layout
        val s = p.starts[i]
        val e = if (i + 1 < p.starts.size) p.starts[i + 1] else l.lineCount
        c.save()
        c.translate(p.margin, p.margin - l.getLineTop(s))
        c.clipRect(0, l.getLineTop(s), l.width, l.getLineTop(e))
        l.draw(c)
        c.restore()
        val foot = TextPaint(p.paint).apply { textSize = p.paint.textSize * 0.7f; color = if (night) 0x99FFFFFF.toInt() else 0x99000000.toInt(); textAlign = Paint.Align.CENTER }
        c.drawText("${i + 1}", p.w / 2f, p.h - p.margin * 0.6f, foot)
    }

    /** Converts the book to a real (vector, selectable) PDF with A5 pages. */
    fun writePdf(out: OutputStream) {
        val w = 420; val h = 595 // A5 in points
        val p = paginate(w, h, 10.5f)
        val doc = PdfDocument()
        try {
            for (i in p.starts.indices) {
                val page = doc.startPage(PdfDocument.PageInfo.Builder(w, h, i + 1).create())
                draw(p, i, page.canvas)
                doc.finishPage(page)
            }
            doc.writeTo(out)
        } finally { doc.close() }
    }
}

class Unsupported(msg: String) : IOException(msg)

/** Opens any supported file by its content (and name as a hint). Returns the source and a title if the file has one. */
fun openSource(file: File, name: String): Pair<PageSource, String?> {
    val head = ByteArray(68).also { b -> file.inputStream().use { it.read(b) } }
    fun starts(vararg b: Int) = b.indices.all { head[it] == b[it].toByte() }
    val ext = name.substringAfterLast('.', "").lowercase()
    val palm = String(head, 60, 8, Charsets.ISO_8859_1)
    return when {
        starts(0x25, 0x50, 0x44, 0x46) -> PdfSource(file) to null // %PDF
        starts(0x50, 0x4B) -> { // PK: zip-based formats
            val z = ZipFile(file)
            val fb2 = z.entries().asSequence().firstOrNull { it.name.endsWith(".fb2", true) }
            when {
                z.getEntry("META-INF/container.xml") != null -> z.use { epub(it) }
                z.getEntry("word/document.xml") != null -> z.use { TextSource(xmlParagraphs(it.text("word/document.xml")), IntArray(0)) to null }
                z.getEntry("content.xml") != null -> z.use { TextSource(xmlParagraphs(it.text("content.xml")), IntArray(0)) to null }
                fb2 != null -> z.use { fb2(xmlText(it.getInputStream(fb2).use { s -> s.readBytes() })) } // .fb2.zip
                else -> cbz(z) to null // comic (CBZ): pictures in a zip
            }
        }
        starts(0x52, 0x61, 0x72, 0x21) -> cbr(file) to null // Rar!: comic (CBR)
        starts(0xD0, 0xCF, 0x11, 0xE0) -> TextSource(docText(file), IntArray(0)) to null // old Word .doc
        palm == "BOOKMOBI" || palm == "TEXtREAd" -> mobi(file)
        ext in setOf("mobi", "azw", "azw3", "prc", "pdb") -> mobi(file)
        ext == "kfx" -> throw Unsupported(t("KFX is Amazon's locked format. Download the book as AZW3 or EPUB instead.", "KFX es el formato cerrado de Amazon. Descarga el libro en AZW3 o EPUB."))
        String(head, 0, 8, Charsets.ISO_8859_1) == "AT&TFORM" -> throw Unsupported(t("DjVu books can't be shown here yet. Convert it to PDF (for example with djvu2pdf) and open that.", "Los libros DjVu aún no se pueden mostrar aquí. Conviértelo a PDF (por ejemplo con djvu2pdf) y abre ese."))
        starts(0x37, 0x7A, 0xBC, 0xAF) -> throw Unsupported(t("7-Zip comics (CB7) can't be opened. Repack it as CBZ.", "Los cómics 7-Zip (CB7) no se pueden abrir. Vuelve a empaquetarlo como CBZ."))
        String(head, 0, 5, Charsets.ISO_8859_1) == "{\\rtf" -> TextSource(rtfText(file.readText(Charsets.ISO_8859_1)), IntArray(0)) to null
        else -> {
            val s = xmlText(file.readBytes())
            when {
                ext == "fb2" || "<FictionBook" in s.take(2000) -> fb2(s)
                ext in setOf("htm", "html", "xhtml") || s.trimStart().startsWith("<") -> TextSource(html(s), IntArray(0)) to null
                else -> TextSource(s, IntArray(0)) to null
            }
        }
    }
}

private fun fb2(s: String) = TextSource(html(s), IntArray(0)) to Regex("<book-title>([^<]+)").find(s)?.groupValues?.get(1)

/** XML text in the encoding its header declares (FB2 is often windows-1251). */
private fun xmlText(b: ByteArray): String {
    val enc = Regex("encoding=[\"']([\\w-]+)").find(String(b, 0, minOf(200, b.size), Charsets.ISO_8859_1))?.groupValues?.get(1)
    return String(b, enc?.let { runCatching { charset(it) }.getOrNull() } ?: Charsets.UTF_8)
}

private fun ZipFile.text(path: String) = getInputStream(getEntry(path) ?: throw IOException(t("Missing ", "Falta ") + path)).bufferedReader().readText()
private fun ZipFile.bytes(path: String) = getEntry(path)?.let { e -> getInputStream(e).use { it.readBytes() } }

internal fun html(s: String, img: Html.ImageGetter? = null): Spanned {
    val body = Regex("<body[^>]*>(.*)</body>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).find(s)?.groupValues?.get(1) ?: s
    val clean = body.replace(Regex("<(style|script)[^>]*>.*?</\\1>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), "")
    // no blue quote bars: Android's parser lets some blockquotes (poems) run on over whole chapters
    return (Html.fromHtml(clean, Html.FROM_HTML_MODE_LEGACY, img, null) as Spannable).apply {
        getSpans(0, length, android.text.style.QuoteSpan::class.java).forEach { removeSpan(it) }
    }
}

private fun attr(tag: String, name: String) = Regex("\\b$name\\s*=\\s*[\"']([^\"']*)[\"']").find(tag)?.groupValues?.get(1)

/** "OEBPS/text" + "../images/a.jpg" -> "OEBPS/images/a.jpg" */
fun resolve(base: String, href: String): String {
    val parts = (if (base.isEmpty()) emptyList() else base.split('/')).toMutableList()
    for (seg in URLDecoder.decode(href.substringBefore('#'), "UTF-8").split('/')) when (seg) {
        ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
        ".", "" -> {}
        else -> parts += seg
    }
    return parts.joinToString("/")
}

private fun epub(z: ZipFile): Pair<PageSource, String?> {
    val opfPath = attr(z.text("META-INF/container.xml").let { Regex("<(?:\\w+:)?rootfile\\b[^>]*>").find(it)!!.value }, "full-path")!!
    val opf = z.text(opfPath)
    val base = opfPath.substringBeforeLast('/', "")
    val items = Regex("<(?:\\w+:)?item\\b[^>]*>").findAll(opf).associate { attr(it.value, "id") to attr(it.value, "href") }
    val spine = Regex("<(?:\\w+:)?itemref\\b[^>]*>").findAll(opf).mapNotNull { items[attr(it.value, "idref")] }
    val out = SpannableStringBuilder()
    val chapters = mutableListOf<Int>()
    for (href in spine) {
        val path = resolve(base, href)
        if (z.getEntry(path) == null) continue
        val dir = path.substringBeforeLast('/', "")
        val getter = Html.ImageGetter { src ->
            z.bytes(resolve(dir, src))?.let { b ->
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(b, 0, b.size, o)
                var sample = 1
                while (maxOf(o.outWidth, o.outHeight) / sample > 1600) sample *= 2
                BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = sample })
            }?.let { BitmapDrawable(Resources.getSystem(), it).apply { setBounds(0, 0, intrinsicWidth, intrinsicHeight) } }
        }
        val chapter = html(z.text(path), getter)
        if (chapter.isBlank()) continue
        if (out.isNotEmpty()) { out.append("\n"); chapters += out.length }
        out.append(chapter.trim())
    }
    val title = Regex("<dc:title[^>]*>([^<]+)").find(opf)?.groupValues?.get(1)?.let { Html.fromHtml(it, 0).toString() }
    return TextSource(out, chapters.toIntArray()) to title
}

/** Paragraph text from DOCX (word/document.xml) or ODT (content.xml) as simple HTML; headings stay bold. */
private fun xmlParagraphs(xml: String): Spanned {
    val p = Xml.newPullParser().apply { setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false); setInput(xml.reader()) }
    val html = StringBuilder()
    val para = StringBuilder()
    var inPara = false
    var heading = false
    var skip = 0 // inside field codes / deleted text
    while (p.next() != XmlPullParser.END_DOCUMENT) {
        when (p.eventType) {
            XmlPullParser.START_TAG -> when (p.name) {
                "w:p", "text:p", "text:h" -> { inPara = true; para.clear(); heading = p.name == "text:h" }
                "w:pStyle" -> p.getAttributeValue(null, "w:val")?.let { if (it.startsWith("Heading") || it == "Title") heading = true }
                "w:instrText", "w:delText" -> skip++
                "w:br", "text:line-break" -> para.append("<br>")
                "w:tab", "text:tab", "text:s" -> para.append(' ')
            }
            XmlPullParser.END_TAG -> when (p.name) {
                "w:instrText", "w:delText" -> skip--
                "w:p", "text:p", "text:h" -> {
                    inPara = false
                    html.append(if (heading) "<h3>$para</h3>" else "<p>$para</p>")
                }
            }
            XmlPullParser.TEXT -> if (inPara && skip == 0) para.append(TextUtils.htmlEncode(p.text))
        }
    }
    return Html.fromHtml(html.toString(), Html.FROM_HTML_MODE_LEGACY)
}

/**
 * Night mode for a rendered PDF page (ARGB pixels, in place): text and paper become light-on-black,
 * but pictures keep their real colors. A PDF page arrives as one image, so pictures are found as
 * clusters of tiles full of mid-tones or color, and each cluster's whole bounding box (plus a tile
 * of margin) is left untouched.
 * shortcut: tile heuristic, not real image positions; a picture made only of black-and-white line art gets inverted like text.
 */
fun nightPixels(px: IntArray, w: Int, h: Int) {
    val t = 24
    val tw = (w + t - 1) / t
    val th = (h + t - 1) / t
    val busy = BooleanArray(tw * th)
    for (ty in 0 until th) for (tx in 0 until tw) {
        var mid = 0
        var n = 0
        for (y in ty * t until minOf(h, ty * t + t)) for (x in tx * t until minOf(w, tx * t + t)) {
            val c = px[y * w + x]
            val r = c shr 16 and 255; val g = c shr 8 and 255; val b = c and 255
            val hi = maxOf(r, g, b); val lo = minOf(r, g, b)
            if (hi - lo > 40 || (r + g + b) / 3 in 60..200) mid++
            n++
        }
        busy[ty * tw + tx] = mid > n * 0.45
    }
    // clusters of busy tiles = pictures; small clusters are just dense text
    val keep = ByteArray(tw * th) // 2 = picture, 1 = its edge and margin (only plain white is darkened)
    val seen = BooleanArray(tw * th)
    val stack = ArrayDeque<Int>()
    for (start in busy.indices) {
        if (!busy[start] || seen[start]) continue
        var x0 = tw; var y0 = th; var x1 = -1; var y1 = -1; var size = 0
        stack.add(start); seen[start] = true
        while (stack.isNotEmpty()) {
            val k = stack.removeLast()
            val kx = k % tw; val ky = k / tw
            size++; x0 = minOf(x0, kx); x1 = maxOf(x1, kx); y0 = minOf(y0, ky); y1 = maxOf(y1, ky)
            for ((nx, ny) in arrayOf(kx - 1 to ky, kx + 1 to ky, kx to ky - 1, kx to ky + 1)) {
                val nk = ny * tw + nx
                if (nx in 0 until tw && ny in 0 until th && busy[nk] && !seen[nk]) { seen[nk] = true; stack.add(nk) }
            }
        }
        if (size < 4) continue
        for (ky in maxOf(0, y0 - 1)..minOf(th - 1, y1 + 1)) for (kx in maxOf(0, x0 - 1)..minOf(tw - 1, x1 + 1)) {
            val inside = ky in y0 + 1 until y1 && kx in x0 + 1 until x1 // edge tiles: plain white is page, not picture
            keep[ky * tw + kx] = maxOf(keep[ky * tw + kx].toInt(), if (inside) 2 else 1).toByte()
        }
    }
    for (y in 0 until h) for (x in 0 until w) {
        val k = keep[(y / t) * tw + x / t].toInt()
        if (k == 2) continue
        val i = y * w + x
        val c = px[i]
        if (k == 1) { if ((c shr 16 and 255) > 235 && (c shr 8 and 255) > 235 && (c and 255) > 235) px[i] = NIGHT_PAPER; continue }
        // 255 -> 17 (NIGHT_PAPER), 0 -> 230: light text on near-black
        fun ch(v: Int) = 230 - v * 213 / 255
        px[i] = (c and -0x1000000) or (ch(c shr 16 and 255) shl 16) or (ch(c shr 8 and 255) shl 8) or ch(c and 255)
    }
}
