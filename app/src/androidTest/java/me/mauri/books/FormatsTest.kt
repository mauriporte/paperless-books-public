package me.mauri.books

import android.graphics.Color
import android.text.Spanned
import android.text.style.ImageSpan
import android.util.Log
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Every ebook format opens: sample files pushed to /data/local/tmp/fmt
 * (adb push <dir> /data/local/tmp/fmt; see README "Testing formats").
 */
class FormatsTest {
    private val dir = File("/data/local/tmp/fmt")

    private fun open(name: String): Pair<PageSource, String?> {
        val f = File(dir, name)
        assumeTrue("missing sample $name", f.canRead())
        return openSource(f, name)
    }

    private fun text(name: String): Triple<TextSource, String, String?> {
        val (src, title) = open(name)
        val t = src as TextSource
        assertTrue("$name: pages", t.prepare(1080, 1600) > 0)
        t.render(0, 1080, 1600, false)
        Log.i("FormatsTest", "$name title=$title chapters=${t.chapters.size} chars=${t.text.length}: ${t.text.take(300).toString().replace('\n', '|')}")
        return Triple(t, t.text.toString(), title)
    }

    private fun pictures(t: TextSource) = (t.text as? Spanned)?.getSpans(0, t.text.length, ImageSpan::class.java)?.size ?: 0

    @Test fun mobi() {
        val (t, s, title) = text("test.mobi")
        assertEquals("Test MOBI Book", title)
        assertTrue("accents", "Café naïve — accents" in s)
        assertTrue("chapter 2", "The second chapter starts" in s)
        assertEquals("one chapter break", 1, t.chapters.size)
        assertEquals("one picture", 1, pictures(t))
    }

    @Test fun azw3() {
        val (t, s, title) = text("alice.azw3")
        assertTrue("title $title", title.orEmpty().contains("Alice"))
        assertTrue("rabbit hole", s.replace("­", "").contains("Rabbit-Hole", ignoreCase = true)) // this edition uses soft hyphens
        assertTrue("pictures: ${pictures(t)}", pictures(t) > 5)
        assertFalse("no markup", "kindle:" in s || "<div" in s)
        assertTrue("chapters", t.chapters.size > 5)
    }

    @Test fun doc() {
        val (_, s, _) = text("SampleDoc.doc")
        assertTrue(s, "I am a test document" in s && "This is page two" in s)
        for (name in listOf("Bug47286.doc", "rasp.doc", "biosketch.doc", "test-fields.doc")) {
            val (_, d, _) = text(name)
            assertTrue("$name has text", d.isNotBlank() && d.length > 50)
            assertFalse("$name: field codes hidden", Regex("\\b(MERGEFIELD|HYPERLINK|PAGEREF|EMBED)\\b").containsMatchIn(d))
        }
        // Word 6/95 is a different format: a clear message, not a crash
        val e = runCatching { open("word95err.doc") }.exceptionOrNull()
        assertTrue("$e", e is Unsupported)
    }

    @Test fun rtf() {
        val (_, s, _) = text("test.rtf")
        assertTrue(s, "RTF Heading" in s)
        assertTrue(s, "Café crème — em dash and ña." in s)
        assertTrue(s, "Link text after the link." in s)
        assertFalse(s, "HYPERLINK" in s || "Hidden title" in s || "Times New Roman" in s || "Test;" in s)
    }

    @Test fun fb2Zip() {
        val (_, s, title) = text("test.fb2.zip")
        assertEquals("Книга", title)
        assertTrue(s, "Привет, мир" in s)
    }

    private fun comic(name: String) {
        val (src, _) = open(name)
        assertTrue(src is ImageSource)
        assertEquals(3, src.prepare(600, 840))
        // natural order: page1 red, page2 green, page10 blue
        val expect = listOf(Color.RED, Color.GREEN, Color.BLUE)
        for (i in 0..2) {
            val c = src.render(i, 600, 840, false).getPixel(300, 420)
            val (r, g, b) = Triple(Color.red(c), Color.green(c), Color.blue(c))
            val got = when (maxOf(r, g, b)) { r -> Color.RED; g -> Color.GREEN; else -> Color.BLUE }
            assertEquals("$name page $i (rgb $r,$g,$b)", expect[i], got)
        }
        src.close()
    }

    @Test fun cbz() = comic("test.cbz")
    @Test fun cbr() = comic("test.cbr")

    @Test fun rar5Message() {
        assumeTrue(File(dir, "test5.cbr").canRead())
        val e = runCatching { openSource(File(dir, "test5.cbr"), "test5.cbr") }.exceptionOrNull()
        assertTrue("$e", e is Unsupported)
    }
}
