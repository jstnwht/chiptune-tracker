package app.chiptune.tracker

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Process
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/** Runs the engine on its own thread and feeds the phone's speaker. */
class AudioOut(context: Context) {
    private val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val rate = manager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()?.takeIf { it in 22050..96000 } ?: 48000
    @Volatile lateinit var engine: Sound
    @Volatile private var running = false
    private var worker: Thread? = null

    fun start() {
        if (running) return
        running = true
        worker = thread(name = "audio") { run() }
    }

    fun stop() {
        running = false
        worker?.join(1000)
        worker = null
    }

    private fun run() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val block = 192
        val b = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(min, block * 4 * 4))
        if (Build.VERSION.SDK_INT >= 26) b.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        val track = try { b.build() } catch (e: Exception) { running = false; return }
        val buf = ShortArray(block * 2)
        track.play()
        while (running) {
            engine.render(buf, block)
            if (track.write(buf, 0, buf.size) < 0) break
        }
        running = false
        track.stop(); track.release()
    }
}

object Wav {
    fun write(song: Song, f: File, rate: Int = 48000) = write(f, rate) { Engine.export(song, rate, write = it) }

    /** [play] hands over blocks of stereo samples, and returns how many samples there were for each side. */
    fun write(f: File, rate: Int, play: ((ShortArray, Int) -> Unit) -> Int) {
        RandomAccessFile(f, "rw").use { o ->
            o.setLength(0)
            o.write(ByteArray(44))
            val out = ByteBuffer.allocate(1 shl 16).order(ByteOrder.LITTLE_ENDIAN)
            val frames = play { b, n ->
                if (out.remaining() < n * 4) { o.write(out.array(), 0, out.position()); out.clear() }
                for (i in 0 until n * 2) out.putShort(b[i])
            }
            o.write(out.array(), 0, out.position())
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()).putInt(36 + frames * 4).put("WAVEfmt ".toByteArray())
            h.putInt(16).putShort(1).putShort(2).putInt(rate).putInt(rate * 4).putShort(4).putShort(16)
            h.put("data".toByteArray()).putInt(frames * 4)
            o.seek(0); o.write(h.array())
        }
    }
}
