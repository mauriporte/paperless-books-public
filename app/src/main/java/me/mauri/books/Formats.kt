package me.mauri.books

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.text.Html
import android.text.SpannableStringBuilder
import com.github.junrar.Archive
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.util.zip.ZipFile

// Extra book formats: Kindle/Palm (MOBI, AZW, AZW3, PDB), comics (CBZ, CBR), RTF and old Word .doc.

private fun u16(b: ByteArray, o: Int) = ((b[o].toInt() and 255) shl 8) or (b[o + 1].toInt() and 255)
private fun u32(b: ByteArray, o: Int) = (u16(b, o) shl 16) or u16(b, o + 2)

/** A decoded picture that fits in max×max (big scans are sampled down). */
fun decodeFit(b: ByteArray, max: Int = 1600): Bitmap? {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(b, 0, b.size, o)
    var sample = 1
    while (maxOf(o.outWidth, o.outHeight) / sample > max) sample *= 2
    return BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = sample })
}

private fun drawable(b: ByteArray?) = b?.let { decodeFit(it) }
    ?.let { BitmapDrawable(Resources.getSystem(), it).apply { setBounds(0, 0, intrinsicWidth, intrinsicHeight) } }

// ---------- Kindle / Palm ----------

/** MOBI, AZW, AZW3 (KF8) and PalmDOC .pdb: the book's HTML (or text) unpacked from its Palm database records. */
fun mobi(file: File): Pair<PageSource, String?> {
    val db = file.readBytes()
    val n = u16(db, 76)
    val offs = IntArray(n) { u32(db, 78 + it * 8) }
    fun rec(i: Int): ByteArray = db.copyOfRange(offs[i], if (i + 1 < n) offs[i + 1] else db.size)
    val r0 = rec(0)
    val compression = u16(r0, 0)
    val textRecords = u16(r0, 8)
    if (u16(r0, 12) != 0) throw Unsupported(t("This Kindle book is locked with DRM, so it can't be opened.", "Este libro de Kindle está protegido con DRM y no se puede abrir."))
    if (compression == 17480) throw Unsupported(t("This Kindle book uses Huffman compression, which isn't supported. Convert it to EPUB with Calibre.", "Este libro de Kindle usa compresión Huffman, que no está soportada. Conviértelo a EPUB con Calibre."))
    val isMobi = r0.size > 20 && String(r0, 16, 4, Charsets.ISO_8859_1) == "MOBI"
    val headLen = if (isMobi) u32(r0, 20) else 0
    val charset = if (isMobi && u32(r0, 28) == 65001) Charsets.UTF_8 else Charset.forName("windows-1252")
    val firstImage = if (isMobi) u32(r0, 0x6C) else -1
    val extraFlags = if (isMobi && headLen >= 0xE4) u16(r0, 0xF2) else 0
    val kf8 = isMobi && u32(r0, 0x24) >= 8

    val text = ByteArrayOutputStream()
    for (i in 1..minOf(textRecords, n - 1)) {
        val r = rec(i)
        val body = r.copyOf(r.size - trailing(r, extraFlags))
        text.write(if (compression == 2) palmDoc(body) else body)
    }
    var s = String(text.toByteArray(), charset)
    if (!isMobi) return TextSource(s, IntArray(0)) to String(db, 0, 32, Charsets.ISO_8859_1).trimEnd('\u0000')

    // pictures: MOBI <img recindex="00012">, KF8 src="kindle:embed:000C" (base 32); both count from the first image record
    s = s.replace(Regex("recindex=\"?(\\d+)\"?")) { "src=\"rec:${it.groupValues[1].toInt()}\"" }
    val pic = Html.ImageGetter { src ->
        val k = when {
            src.startsWith("rec:") -> src.substring(4).toIntOrNull()
            src.startsWith("kindle:embed:") -> src.substring(13).substringBefore('?').toIntOrNull(32)
            else -> null
        } ?: return@ImageGetter null
        firstImage.takeIf { it > 0 && it + k - 1 < n }?.let { drawable(rec(it + k - 1)) }
    }
    // chapters: MOBI marks them with page breaks. KF8 stores each chapter as an almost empty page frame
    // (<html>…</html>) followed by the chapter's text, so a chapter runs from one <html> to the next, frame tags dropped
    val parts = if (kf8) s.replace(Regex("<\\?xml[^>]*>"), "").split(Regex("(?=<html\\b)", RegexOption.IGNORE_CASE))
        else s.split(Regex("<mbp:pagebreak[^>]*>", RegexOption.IGNORE_CASE))
    val out = SpannableStringBuilder()
    val chapters = mutableListOf<Int>()
    for (p in parts) {
        var part = p.replace(Regex("<head\\b.*?</head>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), "")
        if (kf8) part = part.replace(Regex("</?(html|body)\\b[^>]*>", RegexOption.IGNORE_CASE), "")
        val chapter = html(part, pic)
        if (chapter.isBlank()) continue
        if (out.isNotEmpty()) { out.append("\n"); chapters += out.length }
        out.append(chapter.trim())
    }
    val title = runCatching { String(r0, u32(r0, 0x54), u32(r0, 0x58), charset) }.getOrNull()?.takeIf { it.isNotBlank() }
    return TextSource(out, chapters.toIntArray()) to title
}

/** Bytes of trailing entries (index data, multibyte overlap) at the end of a MOBI text record. */
fun trailing(r: ByteArray, flags: Int): Int {
    var num = 0
    var f = flags shr 1
    while (f != 0) {
        if (f and 1 != 0) {
            var bit = 0; var size = 0; var p = r.size - num
            while (p > 0) {
                val v = r[--p].toInt() and 255
                size = size or ((v and 0x7F) shl bit)
                bit += 7
                if (v and 0x80 != 0 || bit >= 28) break
            }
            num += size
        }
        f = f shr 1
    }
    if (flags and 1 != 0 && r.size - num > 0) num += (r[r.size - num - 1].toInt() and 3) + 1
    return num.coerceIn(0, r.size)
}

/** PalmDOC LZ77 decompression. */
fun palmDoc(b: ByteArray): ByteArray {
    val out = ByteArrayOutputStream(b.size * 2)
    var buf = ByteArray(8192); var len = 0
    fun put(x: Int) { if (len == buf.size) buf = buf.copyOf(len * 2); buf[len++] = x.toByte() }
    var i = 0
    while (i < b.size) {
        val c = b[i++].toInt() and 255
        when (c) {
            in 1..8 -> repeat(c) { if (i < b.size) put(b[i++].toInt()) }
            in 0x80..0xBF -> {
                if (i >= b.size) break
                val pair = (c shl 8) or (b[i++].toInt() and 255)
                val dist = (pair shr 3) and 0x7FF
                if (dist == 0 || dist > len) continue // damaged record: skip the copy rather than crash
                repeat((pair and 7) + 3) { put(buf[len - dist].toInt()) }
            }
            in 0xC0..0xFF -> { put(' '.code); put(c xor 0x80) }
            else -> put(c)
        }
    }
    out.write(buf, 0, len)
    return out.toByteArray()
}

// ---------- comics ----------

private val IMAGE = Regex("\\.(jpe?g|png|gif|webp|bmp)$", RegexOption.IGNORE_CASE)

/** Natural order, so page2 comes before page10. */
private val natural = Comparator<String> { a, b ->
    val pa = Regex("\\d+|\\D+").findAll(a.lowercase()).map { it.value }.toList()
    val pb = Regex("\\d+|\\D+").findAll(b.lowercase()).map { it.value }.toList()
    for (k in 0 until minOf(pa.size, pb.size)) {
        val x = pa[k]; val y = pb[k]
        val c = if (x[0].isDigit() && y[0].isDigit()) x.trimStart('0').length.compareTo(y.trimStart('0').length).takeIf { it != 0 } ?: x.compareTo(y) else x.compareTo(y)
        if (c != 0) return@Comparator c
    }
    pa.size - pb.size
}

/** A comic (CBZ/CBR): one picture per page, shown whole in its real colours, day or night. */
class ImageSource(private val names: List<String>, private val load: (String) -> ByteArray, private val onClose: () -> Unit) : PageSource {
    override val aspect: Float = run {
        val b = load(names[0])
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, o)
        if (o.outWidth > 0 && o.outHeight > 0) o.outWidth.toFloat() / o.outHeight else 0.66f
    }
    override fun prepare(w: Int, h: Int) = names.size
    override fun render(i: Int, w: Int, h: Int, night: Boolean): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { out ->
        out.eraseColor(if (night) NIGHT_PAPER else android.graphics.Color.BLACK)
        val pic = decodeFit(load(names[i]), maxOf(w, h) * 2) ?: return@also
        val k = minOf(w.toFloat() / pic.width, h.toFloat() / pic.height)
        val dw = (pic.width * k).toInt(); val dh = (pic.height * k).toInt()
        Canvas(out).drawBitmap(pic, null, Rect((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        pic.recycle()
    }
    override fun close() = onClose()
}

fun cbz(z: ZipFile): PageSource {
    val names = z.entries().asSequence().filter { !it.isDirectory && IMAGE.containsMatchIn(it.name) && "__MACOSX" !in it.name }.map { it.name }.sortedWith(natural).toList()
    if (names.isEmpty()) { z.close(); throw Unsupported(t("This zip file has no pictures or book inside.", "Este zip no tiene imágenes ni libro dentro.")) }
    return ImageSource(names, { n -> z.getInputStream(z.getEntry(n)).use { it.readBytes() } }, z::close)
}

fun cbr(file: File): PageSource {
    val a = try { Archive(file) } catch (e: Exception) {
        throw Unsupported(t("This RAR comic can't be opened (RAR5 archives aren't supported). Repack it as CBZ.", "Este cómic RAR no se puede abrir (los RAR5 no están soportados). Vuelve a empaquetarlo como CBZ."))
    }
    val headers = a.fileHeaders.filter { !it.isDirectory && IMAGE.containsMatchIn(it.fileName) }.associateBy { it.fileName }
    if (headers.isEmpty()) { a.close(); throw Unsupported(t("This RAR file has no pictures inside.", "Este RAR no tiene imágenes dentro.")) }
    return ImageSource(headers.keys.sortedWith(natural), { n -> ByteArrayOutputStream().also { a.extractFile(headers[n], it) }.toByteArray() }, a::close)
}

// ---------- RTF ----------

private val RTF_SKIP = setOf("fonttbl", "colortbl", "stylesheet", "info", "pict", "object", "header", "footer", "headerl", "headerr", "headerf",
    "footerl", "footerr", "footerf", "listtable", "listoverridetable", "rsidtbl", "themedata", "colorschememapping", "datastore",
    "latentstyles", "generator", "xmlnstbl", "mmathPr", "pgdsctbl", "filetbl", "revtbl", "fldinst", "footnote", "bkmkstart", "bkmkend")

/** Plain text of an RTF document: paragraphs kept, formatting, tables of fonts/colours, pictures and field codes dropped. */
fun rtfText(s: String): String {
    val out = StringBuilder()
    val skip = ArrayDeque<Boolean>()
    var skipping = false
    var uc = 1
    var charset = Charset.forName("windows-1252")
    var i = 0
    var groupStart = false
    while (i < s.length) {
        val c = s[i]
        when (c) {
            '{' -> { skip.addLast(skipping); groupStart = true; i++; continue }
            '}' -> { skipping = skip.removeLastOrNull() ?: false; i++ }
            '\\' -> {
                i++
                if (i >= s.length) break
                val n = s[i]
                when {
                    n == '\\' || n == '{' || n == '}' -> { if (!skipping) out.append(n); i++ }
                    n == '\'' -> { // \'hh: a byte in the document's code page
                        val b = s.substring(i + 1, minOf(i + 3, s.length)).toIntOrNull(16)
                        if (b != null && !skipping) out.append(String(byteArrayOf(b.toByte()), charset))
                        i += 3
                    }
                    n == '*' -> { if (groupStart) skipping = true; i++ }
                    n == '~' -> { if (!skipping) out.append(' '); i++ }
                    n == '-' -> i++
                    n == '_' -> { if (!skipping) out.append('-'); i++ }
                    n == '\n' || n == '\r' -> { if (!skipping) out.append('\n'); i++ }
                    n.isLetter() -> {
                        val start = i
                        while (i < s.length && s[i].isLetter()) i++
                        val word = s.substring(start, i)
                        val ns = i
                        if (i < s.length && s[i] == '-') i++
                        while (i < s.length && s[i].isDigit()) i++
                        val num = s.substring(ns, i).toIntOrNull()
                        if (i < s.length && s[i] == ' ') i++
                        if (groupStart && word in RTF_SKIP) skipping = true
                        if (!skipping) when (word) {
                            "par", "line", "sect", "page" -> out.append('\n')
                            "row" -> out.append('\n')
                            "tab", "cell" -> out.append('\t')
                            "emdash" -> out.append('—'); "endash" -> out.append('–')
                            "lquote" -> out.append('‘'); "rquote" -> out.append('’')
                            "ldblquote" -> out.append('“'); "rdblquote" -> out.append('”')
                            "bullet" -> out.append('•')
                            "u" -> if (num != null) {
                                out.append((if (num < 0) num + 65536 else num).toChar())
                                // skip the fallback character(s) that follow \uN
                                var k = uc
                                while (k > 0 && i < s.length) {
                                    if (s[i] == '\\' && i + 1 < s.length && s[i + 1] == '\'') i += 4 else if (s[i] == '{' || s[i] == '}' || s[i] == '\\') break else i++
                                    k--
                                }
                            }
                        }
                        when (word) {
                            "uc" -> uc = num ?: 1
                            "ansicpg" -> num?.let { runCatching { charset = Charset.forName("windows-$it") } }
                        }
                    }
                    else -> i++
                }
            }
            '\r', '\n' -> i++
            else -> { if (!skipping) out.append(c); i++ }
        }
        groupStart = false
    }
    return out.toString().replace(Regex("\n{3,}"), "\n\n").trim()
}

// ---------- old Word .doc (Word 97–2003) ----------

/** Main text of a Word 97–2003 .doc: the compound file's WordDocument stream, read through its piece table. */
fun docText(file: File): String {
    val cfb = Cfb(file)
    val wd = cfb.stream("WordDocument") ?: throw Unsupported(t("This .doc file is not a Word document.", "Este archivo .doc no es un documento de Word."))
    val le = ByteBuffer.wrap(wd).order(ByteOrder.LITTLE_ENDIAN)
    if (le.getShort(0).toInt() and 0xFFFF != 0xA5EC) throw Unsupported(t("This Word file is too old (Word 6/95). Save it as .docx.", "Este archivo de Word es demasiado antiguo (Word 6/95). Guárdalo como .docx."))
    val flags = le.getShort(0x0A).toInt()
    if (flags and 0x0100 != 0) throw Unsupported(t("This Word document is password-protected.", "Este documento de Word está protegido con contraseña."))
    val table = cfb.stream(if (flags and 0x0200 != 0) "1Table" else "0Table") ?: throw IOException(t("Missing Word table stream", "Falta la tabla del documento de Word"))
    // FIB: base (32) | csw + shorts | cslw + longs | cbRgFcLcb + pairs
    val csw = le.getShort(32).toInt()
    val lwAt = 34 + csw * 2
    val cslw = le.getShort(lwAt).toInt()
    val ccpText = le.getInt(lwAt + 2 + 3 * 4)
    val fcLcbAt = lwAt + 2 + cslw * 4 + 2
    val fcClx = le.getInt(fcLcbAt + 33 * 8)
    val lcbClx = le.getInt(fcLcbAt + 33 * 8 + 4)
    val tb = ByteBuffer.wrap(table).order(ByteOrder.LITTLE_ENDIAN)
    var p = fcClx
    while (p < fcClx + lcbClx && table[p].toInt() == 1) p += 3 + (tb.getShort(p + 1).toInt() and 0xFFFF) // Prc: formatting, skip
    if (table[p].toInt() != 2) throw IOException("Word piece table not found")
    val lcb = tb.getInt(p + 1)
    val plc = p + 5
    val pieces = (lcb - 4) / 12
    val sb = StringBuilder()
    for (k in 0 until pieces) {
        val cp0 = tb.getInt(plc + k * 4)
        val cp1 = minOf(tb.getInt(plc + (k + 1) * 4), ccpText)
        if (cp1 <= cp0) continue
        val fcRaw = tb.getInt(plc + (pieces + 1) * 4 + k * 8 + 2)
        val count = cp1 - cp0
        if (fcRaw and 0x40000000 != 0) { // compressed piece: one cp1252 byte per character
            val fc = (fcRaw and 0x40000000.inv()) / 2
            sb.append(String(wd, fc, minOf(count, wd.size - fc), Charset.forName("windows-1252")))
        } else sb.append(String(wd, fcRaw, minOf(count * 2, wd.size - fcRaw), Charsets.UTF_16LE))
    }
    // special characters: fields keep their result only, cells and breaks become plain layout
    val out = StringBuilder()
    val fields = ArrayDeque<Boolean>() // per open field: true while in its code part (hidden), false in its result
    for (ch in sb) when (ch) {
        '\u0013' -> fields.addLast(true)
        '\u0014' -> if (fields.isNotEmpty()) { fields.removeLast(); fields.addLast(false) }
        '\u0015' -> fields.removeLastOrNull()
        else -> if (fields.none { it }) when (ch) {
            '\r', '\u000b', '\u000c' -> out.append('\n')
            '\u0007' -> out.append('\t')
            '\u001e' -> out.append('-')
            '\u0001', '\u0002', '\u0005', '\u0008', '\u001f' -> {}
            else -> out.append(ch)
        }
    }
    return out.toString()
}

/** Minimal reader for OLE2 compound files (the container of .doc): named streams from the directory. */
class Cfb(file: File) {
    private val f = file.readBytes()
    private val le = ByteBuffer.wrap(f).order(ByteOrder.LITTLE_ENDIAN)
    private val sec = 1 shl le.getShort(0x1E).toInt()
    private val mini = 1 shl le.getShort(0x20).toInt()
    private val cutoff = le.getInt(0x38)
    private fun off(s: Int) = (s + 1) * sec
    private val fat: IntArray = run {
        val difat = mutableListOf<Int>()
        for (k in 0 until 109) le.getInt(0x4C + k * 4).let { if (it >= 0) difat += it }
        var d = le.getInt(0x44); var guard = 0
        while (d >= 0 && guard++ < 10_000) {
            for (k in 0 until sec / 4 - 1) le.getInt(off(d) + k * 4).let { if (it >= 0) difat += it }
            d = le.getInt(off(d) + sec - 4)
        }
        IntArray(difat.size * sec / 4) { i -> le.getInt(off(difat[i / (sec / 4)]) + (i % (sec / 4)) * 4) }
    }
    private fun chain(start: Int, table: IntArray): List<Int> {
        val out = mutableListOf<Int>(); var s = start
        while (s >= 0 && s < table.size && out.size < table.size) { out += s; s = table[s] }
        return out
    }
    private fun read(start: Int): ByteArray = ByteArrayOutputStream().apply { chain(start, fat).forEach { write(f, off(it), minOf(sec, f.size - off(it))) } }.toByteArray()
    private val dir = read(le.getInt(0x30))
    private class Entry(val name: String, val type: Int, val left: Int, val right: Int, val child: Int, val start: Int, val size: Int)
    private val entries = ByteBuffer.wrap(dir).order(ByteOrder.LITTLE_ENDIAN).let { b ->
        (0 until dir.size / 128).map { k ->
            val o = k * 128
            val nl = (b.getShort(o + 0x40).toInt() - 2).coerceIn(0, 62)
            Entry(String(dir, o, nl, Charsets.UTF_16LE), dir[o + 0x42].toInt(), b.getInt(o + 0x44), b.getInt(o + 0x48), b.getInt(o + 0x4C), b.getInt(o + 0x74), b.getInt(o + 0x78))
        }
    }
    /** The top-level entries: a .doc can embed other documents whose streams have the same names. */
    private val topLevel: List<Entry> = mutableListOf<Entry>().also { out ->
        val todo = ArrayDeque(listOf(entries.firstOrNull { it.type == 5 }?.child ?: -1))
        while (todo.isNotEmpty() && out.size < entries.size) {
            val k = todo.removeLast()
            if (k !in entries.indices) continue
            out += entries[k]; todo += entries[k].left; todo += entries[k].right
        }
    }
    private val miniFat: IntArray = le.getInt(0x3C).let { s -> if (s < 0) IntArray(0) else read(s).let { b -> IntArray(b.size / 4) { ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).getInt(it * 4) } } }
    private val miniStream by lazy { entries.firstOrNull { it.type == 5 }?.let { read(it.start) } ?: ByteArray(0) }

    fun stream(name: String): ByteArray? {
        val e = topLevel.firstOrNull { it.type == 2 && it.name == name } ?: return null
        if (e.size >= cutoff) return read(e.start).copyOf(e.size)
        val out = ByteArrayOutputStream()
        chain(e.start, miniFat).forEach { out.write(miniStream, it * mini, minOf(mini, miniStream.size - it * mini)) }
        return out.toByteArray().copyOf(e.size)
    }
}
