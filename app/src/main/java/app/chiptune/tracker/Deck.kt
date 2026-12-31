package app.chiptune.tracker

import java.io.File

/** A sound engine: something that can play. */
interface Sound {
    /** Fills [out] with [frames] interleaved stereo frames. */
    fun render(out: ShortArray, frames: Int)
    fun stop()
    val playing: Boolean
}

/**
 * One tracker with its own screens, song format and sound engine. The app holds one for each system, and shows one at a
 * time. To add a system, write a Deck and list it in MainActivity.
 */
interface Deck {
    val sound: Sound

    // The picture, and the game pad around it.
    val picW: Int
    val picH: Int
    val colors: Tracker.Theme
    /** Names of the screens, in two rows of the same length. */
    val tabs: List<String>
    val tab: Int
    fun goToTab(i: Int)
    fun draw(p: Pixels)

    // Buttons
    fun press(b: Btn, repeat: Boolean = false)
    fun release(b: Btn)
    fun releaseAll()
    fun undo()
    fun redo()
    /** Returns to the screen before this one, or says false when there is none. */
    fun back(): Boolean

    // Touches on the picture, in its own pixels
    fun tap(x: Int, y: Int)
    fun channelAt(x: Int, y: Int): Int
    fun solo(c: Int)
    val canScroll: Boolean
    /** Height of one row of a list, as a finger drags it. */
    val rowHeight: Int
    fun scrollBy(rows: Int)
    /** The same to the side, in columns of [COLUMN] pixels. */
    fun scrollSide(cols: Int) {}
    val canScrollSide: Boolean get() = false
    fun inWave(x: Int, y: Int): Boolean
    fun drawWave(x: Int, y: Int, start: Boolean)
    fun endWave()

    // Songs
    var theme: Int
    /** The saved song that is open, which SAVE may replace without asking. */
    var currentFile: String
    val songName: String
    fun songBytes(): ByteArray
    fun openBytes(b: ByteArray): Boolean
    /** Takes a copy of the song as it is now. Calling the result writes it as audio, on any thread. */
    fun wavMaker(): (File) -> Unit
    fun say(s: String)

    companion object { const val COLUMN = 24 }
}
