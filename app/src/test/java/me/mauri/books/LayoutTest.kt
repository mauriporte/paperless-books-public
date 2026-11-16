package me.mauri.books

import org.junit.Assert.assertEquals
import org.junit.Test

class LayoutTest {
    @Test fun spreadPagesAndStates() {
        val s = Spread(spread = true, count = 5)
        assertEquals(3, s.states)               // [_|0] [1|2] [3|4]
        assertEquals(-1, s.left(0)); assertEquals(0, s.right(0))
        assertEquals(1, s.left(1)); assertEquals(2, s.right(1))
        for (p in 0 until 5) assertEquals(p, listOf(s.left(s.stateOf(p)), s.right(s.stateOf(p))).first { it == p })
        assertEquals(2, s.stateOf(99))          // clamped
    }

    @Test fun singlePage() {
        val s = Spread(spread = false, count = 3)
        assertEquals(3, s.states); assertEquals(2, s.right(2)); assertEquals(1, s.pageOf(1))
    }

    @Test fun rescalesPositionWhenPageCountChanges() {
        assertEquals(50, scale(100, 201, 101))
        assertEquals(7, scale(7, 10, 10))
        assertEquals(0, scale(5, 10, 0))
    }

    @Test fun resolvesEpubPaths() {
        assertEquals("OEBPS/images/a b.jpg", resolve("OEBPS/text", "../images/a%20b.jpg"))
        assertEquals("ch1.xhtml", resolve("", "ch1.xhtml#x"))
    }

    @Test fun nightModeDarkensTextButKeepsPictures() {
        val w = 240; val h = 240
        val white = 0xFFFFFFFF.toInt(); val black = 0xFF000000.toInt()
        val px = IntArray(w * h) { white }
        for (y in 10 until 14) for (x in 10 until 200) px[y * w + x] = black            // a line of "text"
        for (y in 120 until 216) for (x in 120 until 216) {                              // a colorful photo
            px[y * w + x] = (0xFF shl 24) or ((x * 2) shl 16) or (y shl 8) or 60
        }
        px[150 * w + 150] = white                                                        // a bright spot inside the photo
        val photo = px.copyOfRange(0, px.size)
        nightPixels(px, w, h)
        assertEquals(17, px[5 * w + 5] and 255)                 // paper -> near black
        assertEquals(230, px[12 * w + 50] and 255)              // text -> light
        for (y in 120 until 216) for (x in 120 until 216) assertEquals(photo[y * w + x], px[y * w + x])
    }
}
