package app.chiptune.tracker

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ViewTest {
    private val song = Song().also { Demo.fill(it) }
    private val engine = Engine(song, 48000, 1)
    private val tracker = Tracker(song, engine, FakeHost())

    private fun view(w: Int, h: Int) = TrackerView(Robolectric.buildActivity(android.app.Activity::class.java).create().get(), tracker) {
        engine.mode != Engine.Mode.STOP
    }.also {
        it.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        it.layout(0, 0, w, h)
    }

    private fun shot(v: TrackerView, name: String) {
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        val f = File("build/shots/$name.png"); f.parentFile!!.mkdirs()
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun touch(v: View, action: Int, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        MotionEvent.obtain(t, t, action, x, y, 0).also { v.dispatchTouchEvent(it); it.recycle() }
    }

    @Test fun pictures() {
        val v = view(1080, 2400)
        engine.playSong(2); engine.render(ShortArray(96000), 48000)
        shot(v, "song")
        for (s in listOf(Screen.CHAIN, Screen.PHRASE, Screen.INSTR, Screen.TABLE, Screen.GROOVE, Screen.SYNTH, Screen.WAVE, Screen.PROJECT, Screen.FILES, Screen.HELP)) {
            tracker.goTo(s); shot(v, s.name.lowercase())
        }
        repeat(7) { tracker.tap(80, 100); shot(v, "help${it + 2}") }
        val bass = Song.INSTR; song.resetInstr(0, Song.T_WAVE)
        tracker.goTo(Screen.PHRASE); shot(v, "silent"); tracker.goTo(Screen.INSTR); shot(v, "instr_wave"); song[bass] = Song.T_WAVE
        tracker.goTo(Screen.PHRASE)
        shot(view(2400, 1080), "wide"); shot(view(1080, 1920), "short"); shot(view(1600, 2560), "tablet"); shot(view(480, 800), "tiny")
    }

    @Test fun touchButtonsAndCells() {
        val v = view(1080, 2400)
        tracker.goTo(Screen.PHRASE)
        val a = Song.PHRASE
        // Tap the note on row 1, then tap it again: it is empty, so a note goes in.
        val s = 6f; val left = (1080 - 960) / 2f; val top = 21.6f
        fun cell(col: Int, row: Int) { val x = left + (col * 8 + 4) * s; val y = top + (row * 10 + 5) * s
            touch(v, MotionEvent.ACTION_DOWN, x, y); touch(v, MotionEvent.ACTION_UP, x, y) }
        assertEquals(0, song[a + 4])
        cell(3, 3); assertEquals(0, song[a + 4])
        cell(3, 3); assertNotEquals(0, song[a + 4])
    }

    @Test fun realActivityStartsAndSurvivesRestart() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        c.pause().stop()
        assertTrue(File(c.get().filesDir, "current.chip").exists())
        c.start().resume().pause().stop().destroy()
        Robolectric.buildActivity(MainActivity::class.java).setup().pause().stop().destroy()
    }
}
