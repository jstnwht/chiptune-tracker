package app.chiptune.tracker

import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import java.io.File
import java.io.OutputStream
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.concurrent.thread

class MainActivity : Activity(), Host {
    /** A system that the app can make music for: its tracker, and where the song being worked on is kept. */
    private class Console(val name: String, val id: Int, val kept: String, val pref: String, val deck: Deck)

    private lateinit var systems: List<Console>
    private lateinit var now: Console
    private val tracker get() = now.deck
    private lateinit var audio: AudioOut
    private lateinit var view: TrackerView
    private var lastBack = 0L

    private val songDir by lazy { File(filesDir, "songs").apply { mkdirs() } }
    private val prefs by lazy { getSharedPreferences("tracker", MODE_PRIVATE) }

    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = tracker.sound.stop()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        volumeControlStream = AudioManager.STREAM_MUSIC
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        upgradeSongs()
        audio = AudioOut(this)
        audio.mono = prefs.getBoolean("mono", false)
        val song = Song(); val nes = NesSong(); val gen = GenSong()
        fun kept(name: String, open: (ByteArray) -> Boolean) = read(File(filesDir, name))?.let(open) ?: false
        if (!kept("current.chip", song::fromBytes)) Demo.fill(song)
        if (!kept("current-nes.chip", nes::fromBytes)) NesDemo.fill(nes)
        if (!kept("current-genesis.chip", gen::fromBytes)) GenDemo.fill(gen)
        systems = listOf(
            Console("Game Boy", Chip.GAME_BOY, "current.chip", "", Tracker(song, Engine(song, audio.rate), this)),
            Console("NES", Chip.NES, "current-nes.chip", "-nes", NesTracker(nes, NesEngine(nes, audio.rate), this)),
            Console("Sega Genesis", Chip.GENESIS, "current-genesis.chip", "-genesis", GenTracker(gen, GenEngine(gen, audio.rate), this)),
        )
        for (s in systems) {
            s.deck.theme = prefs.getInt("theme" + s.pref, prefs.getInt("theme", 0)).coerceIn(0, Tracker.THEMES.size - 1)
            s.deck.currentFile = prefs.getString("file" + s.pref, "")!!
        }
        now = systems.firstOrNull { it.id == prefs.getInt("system", Chip.GAME_BOY) } ?: systems[0]
        audio.engine = tracker.sound
        view = TrackerView(this, tracker) { tracker.sound.playing }
        setContentView(view)
        view.requestFocus()
        if (!prefs.contains("theme")) tracker.say("PRESS START TO PLAY")
        themeChanged()
    }

    override fun onStart() {
        super.onStart()
        audio.start()
        val f = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(unplugged, f, RECEIVER_NOT_EXPORTED)
        else registerReceiver(unplugged, f)
    }

    override fun onPause() {
        view.cancelAll()
        keep()
        super.onPause()
    }

    override fun onStop() {
        unregisterReceiver(unplugged)
        tracker.sound.stop()
        audio.stop()
        super.onStop()
    }

    /** Keeps the song being worked on, saved or not, so that nothing is lost when the app closes. */
    private fun keep() {
        try { replace(File(filesDir, now.kept), tracker.songBytes()) } catch (e: Exception) { toast("Couldn't keep your changes: ${e.message}") }
        prefs.edit().putString("file" + now.pref, tracker.currentFile).apply()
    }

    /** Songs saved before the app knew more than one system get today's file format. */
    private fun upgradeSongs() {
        for (f in songDir.listFiles() ?: emptyArray()) if (f.name.endsWith(".chip"))
            read(f)?.let { Chip.upgrade(it) }?.let { write(f, it) }
    }

    private fun changeTo(s: Console) {
        if (s === now) return
        view.cancelAll()
        tracker.sound.stop()
        keep()
        now = s
        audio.engine = tracker.sound
        tracker.sound.stop() // in case it was left playing
        view.tracker = tracker
        prefs.edit().putInt("system", s.id).apply()
    }

    override fun pickSystem() {
        AlertDialog.Builder(this).setTitle("Make music for").setSingleChoiceItems(systems.map { it.name }.toTypedArray(), systems.indexOf(now)) { d, i ->
            d.dismiss(); changeTo(systems[i])
        }.setNegativeButton("Cancel", null).show()
    }

    override var mono: Boolean
        get() = audio.mono
        set(on) { audio.mono = on; prefs.edit().putBoolean("mono", on).apply() }

    override fun openElsewhere(b: ByteArray): Boolean {
        val s = systems.firstOrNull { it.id == Chip.systemOf(b) && it !== now } ?: return false
        if (!s.deck.openBytes(b)) return false
        changeTo(s)
        return true
    }

    private fun replace(f: File, b: ByteArray) {
        val tmp = File(f.path + ".tmp")
        tmp.writeBytes(b)
        if (!tmp.renameTo(f)) throw java.io.IOException("rename failed")
    }

    override fun onWindowFocusChanged(has: Boolean) {
        super.onWindowFocusChanged(has)
        if (!has) return view.cancelAll()
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.apply {
                systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsets.Type.systemBars())
            }
        } else @Suppress("DEPRECATION") {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        view.cancelAll()
        if (tracker.back()) return view.invalidate()
        val now = System.currentTimeMillis()
        @Suppress("DEPRECATION")
        if (now - lastBack < 2500) super.onBackPressed()
        else { lastBack = now; toast("Go back again to close") }
    }

    // ---- keyboards and game controllers --------------------------------------------------

    private fun button(k: Int) = when (k) {
        KeyEvent.KEYCODE_DPAD_UP -> Btn.UP
        KeyEvent.KEYCODE_DPAD_DOWN -> Btn.DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> Btn.LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> Btn.RIGHT
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_X -> Btn.A
        KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_Z -> Btn.B
        KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_SHIFT_LEFT -> Btn.SELECT
        KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_ENTER -> Btn.START
        else -> null
    }

    override fun onKeyDown(k: Int, e: KeyEvent): Boolean {
        val b = button(k) ?: return super.onKeyDown(k, e)
        if (e.repeatCount == 0) view.press(b)
        return true
    }

    override fun onKeyUp(k: Int, e: KeyEvent): Boolean {
        view.release(button(k) ?: return super.onKeyUp(k, e))
        return true
    }

    // ---- what the tracker asks for -------------------------------------------------------

    private fun list(dir: File, ext: String) = (dir.list() ?: emptyArray())
        .filter { it.endsWith(ext) }.map { URLDecoder.decode(it.removeSuffix(ext), "UTF-8") }.sorted()
    private fun read(f: File) = try { f.readBytes() } catch (e: Exception) { null }
    private fun write(f: File, b: ByteArray) = try { replace(f, b); true } catch (e: Exception) { false }
    private fun fileFor(name: String) = File(songDir, URLEncoder.encode(name, "UTF-8") + ".chip")
    private fun presetDir(kind: String) = File(filesDir, "presets/$kind").apply { mkdirs() }
    private fun presetFor(kind: String, name: String) = File(presetDir(kind), URLEncoder.encode(name, "UTF-8") + ".preset")

    override fun listSongs() = list(songDir, ".chip")
    override fun loadSong(name: String) = read(fileFor(name))
    override fun saveSong(name: String, data: ByteArray) = write(fileFor(name), data)
    override fun deleteSong(name: String) { fileFor(name).delete() }
    override fun listPresets(kind: String) = list(presetDir(kind), ".preset")
    override fun loadPreset(kind: String, name: String) = read(presetFor(kind, name))
    override fun savePreset(kind: String, name: String, data: ByteArray) = write(presetFor(kind, name), data)
    override fun deletePreset(kind: String, name: String) { presetFor(kind, name).delete() }

    override fun askText(title: String, initial: String, max: Int, done: (String) -> Unit) {
        val edit = EditText(this).apply {
            setText(initial); setSelection(text.length); isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            filters = arrayOf(InputFilter.LengthFilter(max))
        }
        val box = FrameLayout(this).apply {
            val m = (20 * resources.displayMetrics.density).toInt()
            setPadding(m, m / 2, m, 0); addView(edit)
        }
        AlertDialog.Builder(this).setTitle(title).setView(box)
            .setPositiveButton("OK") { _, _ -> done(edit.text.toString()) }
            .setNegativeButton("Cancel", null).show()
            .window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        edit.requestFocus()
    }

    override fun confirm(message: String, yes: () -> Unit) {
        AlertDialog.Builder(this).setMessage(message)
            .setPositiveButton("Yes") { _, _ -> yes() }.setNegativeButton("Cancel", null).show()
    }

    override fun showLicenses() {
        val text = (assets.list("licenses") ?: emptyArray()).sortedByDescending { it == "LICENSE" }.joinToString("\n\n") { n ->
            "== $n ==\n\n" + assets.open("licenses/$n").bufferedReader().use { it.readText() }
        }
        AlertDialog.Builder(this).setTitle("Licenses").setMessage(text).setPositiveButton("Close", null).show()
    }

    override fun themeChanged() { prefs.edit().putInt("theme" + now.pref, tracker.theme).apply() }

    override fun exportWav() = create("audio/x-wav", ".wav", WAV)
    override fun exportSong() = create("application/octet-stream", ".chip", SONG)

    private fun create(type: String, ext: String, code: Int) = launch(
        Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type)
            .putExtra(Intent.EXTRA_TITLE, tracker.songName.trim().ifEmpty { "song" }.replace('/', '-').lowercase() + ext), code)

    override fun importSong() = launch(
        Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), OPEN)

    private fun launch(i: Intent, code: Int) {
        @Suppress("DEPRECATION")
        try { startActivityForResult(i, code) } catch (e: Exception) { toast("No file picker on this device") }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val uri = data?.data ?: return
        if (result != RESULT_OK) return
        when (code) {
            WAV -> writeWav(uri)
            SONG -> try {
                contentResolver.openOutputStream(uri, "wt")!!.use { it.write(tracker.songBytes()) }
                tracker.say("SONG FILE MADE")
            } catch (e: Exception) { toast("Couldn't write the file: ${e.message}") }
            OPEN -> {
                val b = try {
                    contentResolver.openInputStream(uri)!!.use { s ->
                        // Song files are far smaller than this; do not read a whole video by mistake.
                        val buf = java.io.ByteArrayOutputStream(); val part = ByteArray(8192)
                        while (buf.size() < 1_000_000) { val n = s.read(part); if (n < 0) break; buf.write(part, 0, n) }
                        buf.toByteArray()
                    }
                } catch (e: Exception) { null }
                if (b == null || !tracker.openBytes(b) && !openElsewhere(b)) toast("That isn't a song from this app")
            }
        }
        view.invalidate()
    }

    private fun writeWav(uri: Uri) {
        toast("Making the audio file…")
        val make = tracker.wavMaker()
        val app = applicationContext
        thread {
            val tmp = File(cacheDir, "export.wav")
            val message = try {
                make(tmp)
                app.contentResolver.openOutputStream(uri, "wt")!!.use { o: OutputStream -> tmp.inputStream().use { it.copyTo(o) } }
                "Audio file saved"
            } catch (e: Exception) { "Couldn't make the audio file: ${e.message}" }
            tmp.delete()
            runOnUiThread { Toast.makeText(app, message, Toast.LENGTH_LONG).show() }
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private companion object { const val WAV = 1; const val SONG = 2; const val OPEN = 3 }
}
