package app.kipimo.sensors

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import app.kipimo.core.Dsp
import kotlin.math.PI
import kotlin.math.sin

/** Listens for a wingbeat (250 to 1000 Hz) and plays a quiet tone tuned from it. Experimental, see the on-screen caveat. */
class MozzieEngine {
    class State(val det: Double, val fout: Double, val spec: FloatArray)

    private val sr = 48000
    private val n = 4096
    val binHz: Double = sr.toDouble() / n
    private var mic: MicSource? = null
    private var track: AudioTrack? = null
    @Volatile private var alive = false
    @Volatile private var targetF = 500.0
    @Volatile private var targetG = 0.0
    @Volatile private var curG = 0.0
    private var det = 0.0
    private var fout = 0.0
    private val tr = Dsp.MzTrack()

    fun start() {
        stop()
        mic = MicSource(sr).start()
        val min = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(sr).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(maxOf(min, sr / 5 * 2)).setTransferMode(AudioTrack.MODE_STREAM).build()
        track = t; det = 0.0; fout = 0.0; targetG = 0.0; curG = 0.0; tr.reset()
        alive = true
        t.play()
        Thread {
            val buf = ShortArray(sr / 50)
            var ph = 0.0; var f = 500.0
            while (alive) {
                for (i in buf.indices) {
                    f += (targetF - f) * 0.0008; curG += (targetG - curG) * 0.0006
                    ph += 2 * PI * f / sr; if (ph > 2 * PI) ph -= 2 * PI
                    buf[i] = (sin(ph) * curG * 32767).toInt().toShort()
                }
                t.write(buf, 0, buf.size)
            }
        }.also { it.isDaemon = true; it.name = "kipimo-tone"; it.start() }
    }

    fun step(ratio: Double, vol: Double, tt: Double): State {
        val m = mic ?: return State(0.0, 0.0, FloatArray(0))
        val spec = Dsp.spectrumDb(m.recent(n), n)
        val toneOn = fout > 0 && curG > .01
        val skip = if (toneOn) doubleArrayOf(fout, 2 * fout, fout / 2) else null
        val gap = ratio == 1.0 && fout > 0 && (tt % 2000) < 300
        val hold = ratio == 1.0 && fout > 0 && !gap && det > 0
        val d: Double? = if (hold) det else tr.push(Dsp.mzPeak(spec, binHz, if (ratio == 1.0) null else skip))
        det = d ?: 0.0
        if (gap) targetG = 0.0
        else if (d != null) { fout = if (fout > 0) fout + (d * ratio - fout) * .25 else d * ratio; targetF = fout; targetG = vol }
        else targetG = 0.0
        return State(det, fout, spec)
    }

    fun stop() {
        alive = false
        try { track?.stop() } catch (_: Exception) {}
        track?.release(); track = null
        mic?.stop(); mic = null
        det = 0.0; fout = 0.0
    }
}
