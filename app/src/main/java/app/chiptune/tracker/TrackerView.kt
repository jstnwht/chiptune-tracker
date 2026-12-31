package app.chiptune.tracker

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/** Shows the tracker's picture with a game pad around it, and turns touches into buttons. */
class TrackerView(context: Context, deck: Deck, private val playing: () -> Boolean) : View(context) {
    private var pixels = Pixels(deck.picW, deck.picH)
    private var bitmap = Bitmap.createBitmap(deck.picW, deck.picH, Bitmap.Config.ARGB_8888)

    /** The tracker on the screen. */
    var tracker: Deck = deck
        set(v) {
            cancelAll()
            field = v
            pixels = Pixels(v.picW, v.picH)
            bitmap = Bitmap.createBitmap(v.picW, v.picH, Bitmap.Config.ARGB_8888)
            place(width, height)
        }
    private val paint = Paint()
    private val round = Paint(Paint.ANTI_ALIAS_FLAG)
    private val handler = Handler(Looper.getMainLooper())

    private val lcd = RectF()
    private var padX = 0f; private var padY = 0f; private var padR = 0f
    private val aBtn = RectF(); private val bBtn = RectF()
    private val select = RectF(); private val start = RectF(); private val undo = RectF()
    private val tabs = Array(10) { RectF() }
    private val inset = Rect()

    /** What each finger is doing. */
    private enum class Role { NONE, PAD, BUTTON, LCD, WAVE, UNDO }
    private class Finger(var role: Role) {
        var dir: Btn? = null
        val buttons = ArrayList<Btn>()
        var x0 = 0f; var y0 = 0f; var moved = false; var used = false; var rows = 0; var cols = 0; var side = false
        var long: Runnable? = null
    }
    private val fingers = HashMap<Int, Finger>()
    private val holders = HashMap<Btn, Int>()

    private val redraw = Runnable { invalidate() }

    private val repeater = object : Runnable {
        var dir: Btn? = null
        override fun run() {
            val d = dir ?: return
            tracker.press(d, true); invalidate()
            handler.postDelayed(this, 60)
        }
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        contentDescription = "Tracker screen and controls"
        setOnApplyWindowInsetsListener { _, w ->
            if (Build.VERSION.SDK_INT >= 28) {
                val c = w.displayCutout
                inset.set(c?.safeInsetLeft ?: 0, c?.safeInsetTop ?: 0, c?.safeInsetRight ?: 0, c?.safeInsetBottom ?: 0)
                place(width, height)
            }
            w
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
        place(w, h)
        if (Build.VERSION.SDK_INT >= 29) systemGestureExclusionRects = listOf(Rect(0, 0, w, h))
    }

    private fun place(width: Int, height: Int) {
        if (width == 0 || height == 0) return
        val l = inset.left.toFloat(); val t = inset.top.toFloat()
        val w = width - l - inset.right; val h = height - t - inset.bottom
        if (h > w) {
            // Upright: picture on top, pad below. The pad always gets at least 40% of the height.
            val s = fit(min(w / tracker.picW, h * 0.6f / tracker.picH))
            val lw = tracker.picW * s; val lh = tracker.picH * s
            val gap = min(w * 0.02f, (w - lw) / 2 + 1)
            lcd.set(l + (w - lw) / 2, t + gap, l + (w + lw) / 2, t + gap + lh)
            val top = lcd.bottom + w * 0.025f
            val room = t + h - top
            val tabH = min(room * 0.12f, w * 0.095f)
            val m = w * 0.02f
            val cols = tracker.tabs.size / 2
            val tw = (w - m * 2) / cols
            for (i in tracker.tabs.indices) {
                val x = l + m + (i % cols) * tw; val y = top + (i / cols) * tabH
                tabs[i].set(x + 4, y + 4, x + tw - 4, y + tabH - 4)
            }
            val padTop = top + tabH * 2
            val rest = t + h - padTop
            val small = min(rest * 0.17f, w * 0.12f)
            val pad = rest - small * 1.85f
            padR = min(pad * 0.46f, w * 0.215f)
            padX = l + w * 0.02f + padR; padY = padTop + pad * 0.52f
            val r = min(w * 0.11f, pad * 0.22f)
            circle(aBtn, l + w - w * 0.035f - r, padY - r * 0.75f, r)
            circle(bBtn, aBtn.centerX() - r * 2.1f, padY + r * 0.75f, r)
            val y = t + h - small * 1.25f
            val bw = w * 0.27f
            pill(select, l + w * 0.44f, y, bw, small * 0.82f)
            pill(start, l + w * 0.77f, y, bw, small * 0.82f)
            pill(undo, l + w * 0.145f, y, w * 0.19f, small * 0.82f)
        } else {
            // Sideways: picture in the middle, pad on the left, buttons on the right.
            val s = fit(min(h / tracker.picH, w * 0.5f / tracker.picW))
            val lw = tracker.picW * s; val lh = tracker.picH * s
            lcd.set(l + (w - lw) / 2, t + (h - lh) / 2, l + (w + lw) / 2, t + (h + lh) / 2)
            val side = (w - lw) / 2
            val m = side * 0.03f
            val cols = tracker.tabs.size / 2
            val tw = (side - m * 2) / cols
            val tabH = h * 0.12f
            for (i in tracker.tabs.indices) {
                val x = (if (i < cols) l else lcd.right) + m + (i % cols) * tw
                tabs[i].set(x + 3, t + h * 0.02f, x + tw - 3, t + h * 0.02f + tabH)
            }
            padR = min(side * 0.42f, h * 0.28f)
            padX = l + side / 2; padY = t + h * 0.5f
            val r = min(side * 0.19f, h * 0.14f)
            val cx = lcd.right + side / 2
            circle(aBtn, cx + r * 1.12f, padY - r * 0.5f, r)
            circle(bBtn, cx - r * 1.12f, padY + r * 0.5f, r)
            val y = t + h * 0.9f
            pill(undo, l + side * 0.24f, y, side * 0.38f, h * 0.11f)
            pill(select, l + side * 0.72f, y, side * 0.46f, h * 0.11f)
            pill(start, cx, y, side * 0.5f, h * 0.11f)
        }
        invalidate()
    }

    /** Where the controls are, for tests. */
    internal fun spots(): Map<String, Pair<Float, Float>> =
        (tracker.tabs.mapIndexed { i, s -> s to tabs[i] } + listOf("A" to aBtn, "B" to bBtn, "SELECT" to select, "START" to start))
            .associate { (n, r) -> n to (r.centerX() to r.centerY()) } + ("PAD" to (padX - padR * 0.7f to padY))

    /** Whole-number scaling keeps every pixel the same size, unless it would waste much room. */
    private fun fit(s: Float): Float { val i = s.toInt().toFloat(); return if (i >= 1 && i / s > 0.88f) i else s }
    private fun circle(r: RectF, x: Float, y: Float, rad: Float) = r.set(x - rad, y - rad, x + rad, y + rad)
    private fun pill(r: RectF, x: Float, y: Float, w: Float, h: Float) = r.set(x - w / 2, y - h / 2, x + w / 2, y + h / 2)

    // ---- drawing ------------------------------------------------------------------------

    override fun onDraw(c: Canvas) {
        val t = tracker.colors
        c.drawColor(t.body)
        tracker.draw(pixels)
        bitmap.setPixels(pixels.px, 0, tracker.picW, 0, 0, tracker.picW, tracker.picH)
        round.color = t.bg
        val e = lcd.width() * 0.012f
        c.drawRoundRect(lcd.left - e, lcd.top - e, lcd.right + e, lcd.bottom + e, e * 1.5f, e * 1.5f, round)
        c.drawBitmap(bitmap, null, lcd, paint)

        for (i in tracker.tabs.indices) {
            val on = tracker.tab == i
            round.color = if (on) t.accent else t.bg
            c.drawRoundRect(tabs[i], 10f, 10f, round)
            label(c, tracker.tabs[i], tabs[i], if (on) t.bg else t.fg, 0.62f)
        }

        // Direction pad
        val arm = padR * 0.36f
        round.color = t.bg
        c.drawRoundRect(padX - padR, padY - arm, padX + padR, padY + arm, arm * .3f, arm * .3f, round)
        c.drawRoundRect(padX - arm, padY - padR, padX + arm, padY + padR, arm * .3f, arm * .3f, round)
        for ((b, dx, dy) in DIRS) {
            val on = b in holders
            round.color = if (on) t.accent else t.dim
            val x = padX + dx * padR * 0.68f; val y = padY + dy * padR * 0.68f
            c.drawCircle(x, y, arm * if (on) 0.42f else 0.24f, round)
        }

        for ((b, r) in listOf(Btn.A to aBtn, Btn.B to bBtn)) {
            val on = b in holders
            round.color = if (on) t.fg else t.accent
            c.drawOval(r, round)
            label(c, b.name, r, t.bg, 0.4f)
        }
        for ((r, s, on) in listOf(Triple(select, "SELECT", Btn.SELECT in holders),
            Triple(start, if (playing()) "STOP" else "START", Btn.START in holders), Triple(undo, "UNDO", false))) {
            round.color = if (on) t.accent else t.bg
            c.drawRoundRect(r, r.height() / 2, r.height() / 2, round)
            label(c, s, r, if (on) t.bg else t.fg, 0.7f)
        }
        handler.removeCallbacks(redraw)
        if (playing() || fingers.isNotEmpty()) postInvalidateOnAnimation()
        else if (isAttachedToWindow) handler.postDelayed(redraw, 120)
    }

    /** Text in the tracker's own font, centered and sized to fill part of the box. */
    private fun label(c: Canvas, s: String, box: RectF, color: Int, fill: Float) {
        val cols = s.length * 6 - 1
        val px = min(box.width() * fill / cols, box.height() * 0.5f / 7).let { if (it >= 2) it.toInt().toFloat() else it }
        val x0 = box.centerX() - cols * px / 2; val y0 = box.centerY() - 7 * px / 2
        paint.color = color
        s.forEachIndexed { i, ch ->
            for (col in 0..4) for (row in 0..6) if (Pixels.bit(ch.code - 32, col, row)) {
                val x = x0 + (i * 6 + col) * px; val y = y0 + row * px
                c.drawRect(x, y, x + px, y + px, paint)
            }
        }
        paint.color = -1
    }

    // ---- touch --------------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val i = e.actionIndex
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (fingers.isNotEmpty()) cancelAll() // a finger whose lifting was never reported
                down(e.getPointerId(i), e.getX(i), e.getY(i))
            }
            MotionEvent.ACTION_POINTER_DOWN -> down(e.getPointerId(i), e.getX(i), e.getY(i))
            MotionEvent.ACTION_MOVE -> for (p in 0 until e.pointerCount) moved(e.getPointerId(p), e.getX(p), e.getY(p))
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> up(e.getPointerId(i), e.getX(i), e.getY(i))
            MotionEvent.ACTION_CANCEL -> cancelAll()
        }
        invalidate()
        return true
    }

    private fun lx(x: Float) = ((x - lcd.left) / lcd.width() * tracker.picW).toInt()
    private fun ly(y: Float) = ((y - lcd.top) / lcd.height() * tracker.picH).toInt()

    private fun down(id: Int, x: Float, y: Float) {
        val f = Finger(Role.NONE)
        f.x0 = x; f.y0 = y
        fingers[id] = f
        if (lcd.contains(x, y)) {
            if (tracker.inWave(lx(x), ly(y))) {
                if (holders.isNotEmpty()) return
                f.role = Role.WAVE
                tracker.drawWave(lx(x), ly(y), true)
                return
            }
            f.role = Role.LCD
            val c = tracker.channelAt(lx(x), ly(y))
            if (c >= 0) hold(f) { tracker.solo(c) }
            return
        }
        for (t in tracker.tabs.indices) if (tabs[t].contains(x, y)) {
            // Works whatever else is held, and lets go of it, so that nothing carries over to the new screen.
            cancelAll()
            tracker.goToTab(t); buzz()
            return
        }
        if (undo.contains(x, y)) {
            f.role = Role.UNDO
            buzz(); hold(f) { tracker.redo() }
            return
        }
        for ((b, r) in listOf(Btn.SELECT to select, Btn.START to start)) if (r.contains(x, y)) {
            f.role = Role.BUTTON; f.buttons += b; press(b); return
        }
        // The buttons go first where their reach overlaps that of the direction pad.
        val onButton = nearButton(x, y, 1.1f) != null
        if (!onButton && hypot(x - padX, y - padY) < padR * 1.25f) {
            f.role = Role.PAD
            setDir(f, direction(x, y))
            return
        }
        nearButton(x, y, 1.35f)?.let { f.role = Role.BUTTON; f.buttons += it; press(it) }
    }

    private fun moved(id: Int, x: Float, y: Float) {
        val f = fingers[id] ?: return
        when (f.role) {
            Role.PAD -> setDir(f, direction(x, y))
            // Rolling the thumb from B onto A holds both, as on a real pad.
            Role.BUTTON -> if (Btn.A in f.buttons || Btn.B in f.buttons) nearButton(x, y, 0.95f)?.let {
                if (it !in f.buttons && it !in holders) { f.buttons += it; press(it) }
            }
            Role.WAVE -> tracker.drawWave(lx(x), ly(y), false)
            Role.LCD -> {
                val row = lcd.height() * tracker.rowHeight / tracker.picH
                if (!f.moved && abs(y - f.y0) + abs(x - f.x0) > row * 0.8f) { f.moved = true; f.side = tracker.canScrollSide && abs(x - f.x0) > abs(y - f.y0); f.long?.let(handler::removeCallbacks) }
                if (f.moved && f.side) {
                    val n = ((f.x0 - x) / (lcd.width() * Deck.COLUMN / tracker.picW)).toInt()
                    if (n != f.cols) { tracker.scrollSide(n - f.cols); f.cols = n }
                } else if (f.moved && tracker.canScroll) {
                    val n = ((f.y0 - y) / row).toInt()
                    if (n != f.rows) { tracker.scrollBy(n - f.rows); f.rows = n }
                }
            }
            else -> {}
        }
    }

    private fun up(id: Int, x: Float, y: Float) {
        val f = fingers.remove(id) ?: return
        f.long?.let(handler::removeCallbacks)
        when (f.role) {
            Role.PAD -> setDir(f, null)
            Role.BUTTON -> for (b in f.buttons.reversed()) release(b)
            Role.LCD -> if (!f.moved && !f.used && holders.isEmpty()) tracker.tap(lx(x), ly(y))
            Role.WAVE -> tracker.endWave()
            Role.UNDO -> if (!f.used) tracker.undo()
            Role.NONE -> {}
        }
    }

    fun cancelAll() {
        if (fingers.values.any { it.role == Role.WAVE }) tracker.endWave()
        for (f in fingers.values) f.long?.let(handler::removeCallbacks)
        fingers.clear(); holders.clear()
        repeater.dir = null; handler.removeCallbacks(repeater)
        tracker.releaseAll()
    }

    private fun hold(f: Finger, action: () -> Unit) {
        f.long = Runnable { f.used = true; buzz(); action(); invalidate() }.also { handler.postDelayed(it, 450) }
    }

    private fun nearButton(x: Float, y: Float, reach: Float): Btn? {
        val da = hypot(x - aBtn.centerX(), y - aBtn.centerY()); val db = hypot(x - bBtn.centerX(), y - bBtn.centerY())
        return if (min(da, db) > aBtn.width() / 2 * reach) null else if (da < db) Btn.A else Btn.B
    }

    private fun direction(x: Float, y: Float): Btn? {
        val dx = x - padX; val dy = y - padY
        if (hypot(dx, dy) < padR * 0.18f) return null
        return if (abs(dx) > abs(dy)) (if (dx < 0) Btn.LEFT else Btn.RIGHT) else if (dy < 0) Btn.UP else Btn.DOWN
    }

    private fun setDir(f: Finger, d: Btn?) {
        if (f.dir == d) return
        f.dir?.let { release(it) }
        f.dir = d
        d?.let { press(it) }
    }

    /** Also used for keyboards and game controllers. */
    fun press(b: Btn) {
        holders[b] = (holders[b] ?: 0) + 1
        if (holders[b]!! > 1) return
        buzz()
        tracker.press(b)
        if (b.ordinal < 4) {
            repeater.dir = b
            handler.removeCallbacks(repeater); handler.postDelayed(repeater, 300)
        }
        invalidate()
    }

    fun release(b: Btn) {
        val n = (holders[b] ?: return) - 1
        if (n > 0) { holders[b] = n; return }
        holders.remove(b)
        if (repeater.dir == b) { repeater.dir = null; handler.removeCallbacks(repeater) }
        tracker.release(b)
        invalidate()
    }

    private fun buzz() { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }

    private companion object {
        val DIRS = listOf(Triple(Btn.UP, 0, -1), Triple(Btn.DOWN, 0, 1), Triple(Btn.LEFT, -1, 0), Triple(Btn.RIGHT, 1, 0))
    }
}
