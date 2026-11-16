package me.mauri.books

import android.graphics.Bitmap
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.systemGestureExclusion
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Book layout. A "state" is what lies open: one page on phones, a left+right spread on tablets
 * (state 0 = the cover alone on the right, state s = pages 2s-1 | 2s).
 */
class Spread(val spread: Boolean, val count: Int) {
    val states = if (spread) count / 2 + 1 else count
    fun left(s: Int) = if (spread) 2 * s - 1 else -1
    fun right(s: Int) = if (spread) 2 * s else s
    fun exists(p: Int) = p in 0 until count
    fun pageOf(s: Int) = if (spread) maxOf(0, 2 * s - 1) else s
    fun stateOf(p: Int) = (if (spread) (p + 1) / 2 else p).coerceIn(0, maxOf(0, states - 1))
}

@Composable
fun BookView(
    src: PageSource,
    start: (count: Int, current: Int?) -> Int,
    jump: Int?,
    onJumped: () -> Unit,
    onPage: (page: Int, count: Int, lastVisible: Int) -> Unit,
    onCenterTap: () -> Unit,
    night: Boolean = false,
) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val wPx = constraints.maxWidth.toFloat()
    val hPx = constraints.maxHeight.toFloat()
    val isSpread = wPx > hPx && LocalConfiguration.current.smallestScreenWidthDp >= 600 // tablet held sideways: open book; upright or phone: one page
    val cols = if (isSpread) 2 else 1
    val pad = with(LocalDensity.current) { 10.dp.toPx() }
    val aw = (wPx - 2 * pad) / cols
    val ah = hPx - 2 * pad
    var pw = aw
    var ph = ah
    src.aspect?.let { a -> ph = ah; pw = ph * a; if (pw > aw) { pw = aw; ph = pw / a } }
    val x0 = (wPx - pw * cols) / 2
    val y0 = (hPx - ph) / 2
    val sheet = RectF(x0 + (cols - 1) * pw, y0, x0 + cols * pw, y0 + ph) // the right (turning) page
    val leftRect = RectF(x0, y0, x0 + pw, y0 + ph)
    val iw = pw.toInt()
    val ih = ph.toInt()

    val onPageNow by rememberUpdatedState(onPage)
    var layout by remember(src, iw, ih, isSpread) { mutableStateOf<Spread?>(null) }
    var state by remember(src, iw, ih, isSpread) { mutableIntStateOf(0) }
    val bitmaps = remember(src, iw, ih, night) { mutableStateMapOf<Int, Bitmap>() }
    var turnFrom by remember { mutableIntStateOf(-1) } // state being turned forward, -1 = none
    var corner by remember { mutableStateOf(Offset.Zero) }
    var bottom by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val current = remember { intArrayOf(-1, 0) } // last reported page/count, survives re-layout (rotation)
    // pinch zoom: kept across page turns; pan = offset of the zoomed page from the centre
    var zoom by remember(src) { mutableFloatStateOf(1f) }
    var pan by remember(src) { mutableStateOf(Offset.Zero) }
    fun maxPan(z: Float = zoom) = Offset((z - 1) * wPx / 2, (z - 1) * hPx / 2)
    fun clampPan(p: Offset, z: Float = zoom) = maxPan(z).let { m -> Offset(p.x.coerceIn(-m.x, m.x), p.y.coerceIn(-m.y, m.y)) }
    val quality = when { zoom >= 1.75f -> 2f; zoom >= 1.25f -> 1.5f; else -> 1f } // sharper pages while zoomed

    LaunchedEffect(src, iw, ih, isSpread) {
        if (iw <= 0 || ih <= 0) return@LaunchedEffect
        val n = src.prepareAsync(iw, ih)
        val l = Spread(isSpread, n)
        state = l.stateOf(start(n, if (current[0] < 0) null else scale(current[0], current[1], n)))
        layout = l
    }
    LaunchedEffect(state, layout, bitmaps, quality) {
        val l = layout ?: return@LaunchedEffect
        current[0] = l.pageOf(state); current[1] = l.count
        onPageNow(l.pageOf(state), l.count, if (l.exists(l.right(state))) l.right(state) else l.pageOf(state))
        val want = listOf(state, state + 1, state - 1).flatMap { listOf(l.right(it), l.left(it)) }.filter(l::exists)
        bitmaps.keys.filter { it !in want }.forEach { bitmaps.remove(it) }
        val shown = setOf(l.left(state), l.right(state))
        // only the open page(s) get the sharp zoomed render; the neighbours stay normal size to save memory
        for (p in want.sortedBy { it !in shown }) {
            val q = if (p in shown) quality else 1f
            val w = (iw * q).toInt()
            if (bitmaps[p]?.width != w) bitmaps[p] = src.renderAsync(p, w, (ih * q).toInt(), night)
        }
    }
    LaunchedEffect(jump, layout) {
        val l = layout ?: return@LaunchedEffect
        if (jump != null) { state = l.stateOf(jump); onJumped() }
    }

    val l = layout
    if (l == null) {
        Box(Modifier.fillMaxSize().wrapContentSize(Alignment.Center)) { CircularProgressIndicator() }
        return@BoxWithConstraints
    }

    fun cornerStart() = Offset(sheet.right, if (bottom) sheet.bottom else sheet.top)
    fun cornerEnd() = Offset(sheet.left - pw, if (bottom) sheet.bottom else sheet.top) // flat on the left of the spine
    // the page is held at the spine: its corner can't move further from the spine than the page allows
    fun clamp(p: Offset): Offset {
        fun to(p: Offset, a: Offset, r: Float) = (p - a).let { d -> if (d.getDistance() > r) a + d * (r / d.getDistance()) else p }
        val a = Offset(sheet.left, if (bottom) sheet.bottom else sheet.top)
        val b = Offset(sheet.left, if (bottom) sheet.top else sheet.bottom)
        return to(to(p, a, pw), b, hypot(pw, ph))
    }
    fun finish(toEnd: Boolean, lift: Boolean) = scope.launch {
        busy = true
        val from = corner
        val target = if (toEnd) cornerEnd() else cornerStart()
        val dur = (220 + 380 * ((from - target).getDistance() / (2 * pw))).toInt().coerceAtMost(600)
        animate(0f, 1f, animationSpec = tween(dur)) { v, _ ->
            val up = if (lift) sin(PI * v).toFloat() * ph * 0.12f * (if (bottom) -1 else 1) else 0f
            corner = from + (target - from) * v + Offset(0f, up)
        }
        val old = state
        state = if (toEnd) turnFrom + 1 else turnFrom
        turnFrom = -1
        // zoomed: a new page starts at its top-left, a previous one at its bottom-right
        if (zoom > 1f && state != old) pan = if (state > old) maxPan() else -maxPan()
        busy = false
    }

    Canvas(
        Modifier.fillMaxSize()
            .systemGestureExclusion() // page corners sit on the screen edges: keep the back swipe from stealing the drag
            .pointerInput(l, sheet, zoom > 1f) {
                detectTapGestures(onDoubleTap = if (zoom > 1f) ({ zoom = 1f; pan = Offset.Zero }) else null) { o ->
                    if (busy) return@detectTapGestures
                    bottom = true
                    when {
                        o.x > wPx * 0.62f && state < l.states - 1 -> { turnFrom = state; corner = cornerStart(); finish(true, true) }
                        o.x < wPx * 0.38f && state > 0 -> { turnFrom = state - 1; corner = cornerEnd(); finish(false, true) }
                        o.x in wPx * 0.38f..wPx * 0.62f -> onCenterTap()
                    }
                }
            }
            .pointerInput(l, sheet) {
                val tracker = VelocityTracker()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var mode = 0 // 0 undecided, 1 page curl, 2 pan, 3 pinch, -1 ignore
                    var forward = true
                    var origin = Offset.Zero
                    tracker.resetTracking()
                    do {
                        val ev = awaitPointerEvent()
                        val pressed = ev.changes.filter { it.pressed }
                        if (pressed.size >= 2 && mode != 1) mode = 3
                        when (mode) {
                            3 -> {
                                val centroid = ev.calculateCentroid()
                                // the event that lifts the fingers has no centroid: skip it, or pan becomes NaN and the page vanishes
                                if (centroid.isSpecified) {
                                    val z = (zoom * ev.calculateZoom()).coerceIn(1f, 4f)
                                    val c = centroid - Offset(wPx / 2, hPx / 2)
                                    pan = clampPan(c - (c - pan) * (z / zoom) + ev.calculatePan(), z)
                                    zoom = z
                                }
                                ev.changes.forEach { it.consume() }
                            }
                            0 -> pressed.firstOrNull()?.let { ch ->
                                val dx = ch.position.x - down.position.x
                                if ((ch.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                                    // zoomed: drag moves around the page, until the page edge is reached in the swipe direction
                                    val atEdge = (dx < 0 && pan.x <= -maxPan().x + 1f) || (dx > 0 && pan.x >= maxPan().x - 1f)
                                    if (zoom > 1f && !atEdge) mode = 2
                                    else {
                                        forward = if (zoom > 1f) dx < 0 else down.position.x > (if (isSpread) sheet.left else sheet.centerX())
                                        if (busy || (forward && state >= l.states - 1) || (!forward && state <= 0)) mode = -1
                                        else {
                                            mode = 1
                                            bottom = down.position.y > sheet.centerY()
                                            turnFrom = if (forward) state else state - 1
                                            origin = if (forward) cornerStart() else cornerEnd()
                                            corner = origin
                                        }
                                    }
                                }
                            }
                            2 -> { ev.calculatePan().takeIf { it.isSpecified }?.let { pan = clampPan(pan + it) }; ev.changes.forEach { it.consume() } }
                            1 -> ev.changes.firstOrNull()?.let { ch ->
                                tracker.addPosition(ch.uptimeMillis, ch.position)
                                corner = clamp(origin + (ch.position - down.position) / zoom)
                                ch.consume()
                            }
                        }
                    } while (ev.changes.any { it.pressed })
                    if (mode == 1) {
                        val vx = tracker.calculateVelocity().x
                        val toEnd = when {
                            vx < -900 -> true
                            vx > 900 -> false
                            forward -> corner.x < origin.x - pw * 0.25f
                            else -> corner.x < origin.x + pw * 0.25f
                        }
                        finish(toEnd, false)
                    }
                }
            }
    ) {
        drawIntoCanvas { c ->
            val nc = c.nativeCanvas
            nc.translate(wPx / 2 + pan.x, hPx / 2 + pan.y); nc.scale(zoom, zoom); nc.translate(-wPx / 2, -hPx / 2)
            val d = Drawer(nc, bitmaps, l, sheet, leftRect, night)
            if (turnFrom < 0 || (cornerStart() - corner).getDistance() < 1f) d.still(if (turnFrom < 0) state else turnFrom)
            else d.curl(turnFrom, cornerStart(), corner)
        }
    }
}

private val pagePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
private val paperPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = PAPER; setShadowLayer(18f, 0f, 4f, 0x99000000.toInt()) }
private val flatPaper = Paint().apply { color = PAPER }
private val shade = Paint(Paint.ANTI_ALIAS_FLAG)
private class Drawer(val c: android.graphics.Canvas, val bmp: Map<Int, Bitmap>, val l: Spread, val sheet: RectF, val leftRect: RectF, night: Boolean) {
    init { (if (night) NIGHT_PAPER else PAPER).let { paperPaint.color = it; flatPaper.color = it } }

    fun page(r: RectF, p: Int, shadow: Boolean = true) {
        if (!l.exists(p)) return
        if (shadow) c.drawRect(r, paperPaint) else c.drawRect(r, flatPaper)
        bmp[p]?.let { c.drawBitmap(it, null, r, pagePaint) }
    }

    fun spine() {
        if (!l.spread) return
        val x = sheet.left
        val w = sheet.width() * 0.06f
        shade.shader = LinearGradient(x - w, 0f, x + w, 0f, intArrayOf(0, 0x40000000, 0x66000000, 0x40000000, 0), floatArrayOf(0f, 0.4f, 0.5f, 0.6f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(x - w, sheet.top, x + w, sheet.bottom, shade)
    }

    fun still(s: Int) {
        if (l.spread) page(leftRect, l.left(s))
        page(sheet, l.right(s))
        if (l.exists(l.left(s)) && l.exists(l.right(s))) spine()
    }

    /** Turn state [s] forward with the page corner dragged from [from] to [p]: classic fold reflected across the crease. */
    fun curl(s: Int, from: Offset, p: Offset) {
        val d = from - p
        val len = d.getDistance()
        val n = d / len // points from the crease towards the lifted corner
        val m = (from + p) / 2f
        val sheetPath = Path().apply { addRect(sheet, Path.Direction.CW) }
        val keep = Path().apply { op(sheetPath, half(m, n, -1f), Path.Op.INTERSECT) }
        val flap = Path().apply { op(sheetPath, half(m, n, 1f), Path.Op.INTERSECT) }

        if (l.spread) page(leftRect, l.left(s))
        page(sheet, l.right(s + 1))                       // revealed underneath
        c.save(); c.clipPath(keep); page(sheet, l.right(s), shadow = false); c.restore()
        if (l.exists(l.left(s)) || l.exists(l.right(s + 1))) spine()

        // shadow the lifted page casts on the page underneath, along the crease
        c.save(); c.clipPath(flap)
        val sw = minOf(len * 0.5f, sheet.width() * 0.12f)
        shade.shader = LinearGradient(m.x, m.y, m.x + n.x * sw, m.y + n.y * sw, 0x77000000, 0, Shader.TileMode.CLAMP)
        c.drawPaint(shade)
        c.restore()

        // back of the turning page: the crease reflection of the flap
        val ref = reflection(m, n)
        val flapBack = Path().also { flap.transform(ref, it) }
        c.drawPath(flapBack, paperPaint)
        c.save()
        c.concat(ref)
        c.clipPath(flap)
        c.save(); c.scale(-1f, 1f, sheet.centerX(), 0f) // reflect + mirror = the back page reads normally once it lands
        if (l.spread) page(sheet, l.left(s + 1), shadow = false)
        else bmp[l.right(s)]?.let { // paper show-through of the front on a single page
            c.drawRect(sheet, flatPaper)
            c.drawBitmap(it, null, sheet, Paint(pagePaint).apply { alpha = 38 })
        }
        c.restore()
        shade.shader = LinearGradient(m.x, m.y, m.x + n.x * len * 0.5f, m.y + n.y * len * 0.5f,
            intArrayOf(0x55000000, 0x11000000, 0x22000000), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
        c.drawPaint(shade)
        c.restore()
    }

    private fun half(m: Offset, n: Offset, side: Float): Path {
        val big = 20000f
        val t = Offset(-n.y, n.x) * big
        val k = n * (big * side)
        return Path().apply {
            moveTo(m.x + t.x, m.y + t.y); lineTo(m.x - t.x, m.y - t.y)
            lineTo(m.x - t.x + k.x, m.y - t.y + k.y); lineTo(m.x + t.x + k.x, m.y + t.y + k.y); close()
        }
    }

    /** mirror across the line through m with normal n */
    private fun reflection(m: Offset, n: Offset) = Matrix().apply {
        val dot = 2 * (m.x * n.x + m.y * n.y)
        setValues(floatArrayOf(1 - 2 * n.x * n.x, -2 * n.x * n.y, dot * n.x, -2 * n.x * n.y, 1 - 2 * n.y * n.y, dot * n.y, 0f, 0f, 1f))
    }
}
