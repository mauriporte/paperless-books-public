package me.mauri.books

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test

/** Pinch zoom on the reader: a corner that shows the background at 1x shows paper when zoomed, and stays zoomed after a page turn. */
class ZoomTest {
    @get:Rule val rule = createComposeRule()

    private val pages = object : PageSource {
        override val aspect = 0.7f
        override fun prepare(w: Int, h: Int) = 6
        override fun render(i: Int, w: Int, h: Int, night: Boolean): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(PAPER) }
        override fun close() {}
    }

    // bottom-right corner: page margin (background) at 1x, paper when zoomed in, also at the new page's top-left view
    private fun corner() = rule.onNodeWithTag("book").captureToImage().asAndroidBitmap().let { it.getPixel(it.width - it.width / 100 - 1, it.height - it.height / 100 - 1) }

    @Test fun pinchZoomsAndZoomSurvivesPageTurn() {
        var page = -1
        rule.setContent {
            Box(Modifier.size(500.dp, 700.dp).testTag("book")) {
                BookView(pages, start = { _, _ -> 0 }, jump = null, onJumped = {}, onPage = { p, _, _ -> page = p }, onCenterTap = {})
            }
        }
        rule.waitUntil(5000) { page == 0 }
        rule.waitForIdle()
        assertNotEquals("corner shows background at 1x", PAPER, corner())

        rule.onNodeWithTag("book").performTouchInput {
            pinch(center - Offset(40f, 0f), center - Offset(400f, 0f), center + Offset(40f, 0f), center + Offset(400f, 0f))
        }
        rule.waitForIdle()
        assertEquals("zoomed in: paper reaches the corner", PAPER, corner())

        // turn the page with a tap on the right side; the zoom stays
        rule.onNodeWithTag("book").performTouchInput { click(Offset(width * 0.9f, height * 0.5f)) }
        rule.waitUntil(5000) { page == 1 }
        rule.waitForIdle()
        assertEquals("still zoomed after the page turn", PAPER, corner())
    }
}
