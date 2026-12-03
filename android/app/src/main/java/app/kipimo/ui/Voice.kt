package app.kipimo.ui

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.tts.TextToSpeech
import java.util.Locale

/** Spoken prompts, tone cues and haptics. All optional, all local. */
object Voice {
    private var tts: TextToSpeech? = null
    private var ready = false
    private lateinit var ctx: Context

    fun init(c: Context) {
        ctx = c.applicationContext
        if (tts == null) tts = TextToSpeech(ctx) { st -> ready = st == TextToSpeech.SUCCESS }
    }

    fun speak(text: String, lang: String) {
        val t = tts ?: return
        if (!ready) return
        try {
            val loc = when (lang) { "sw" -> Locale("sw", "KE"); "fr" -> Locale.FRENCH; "pt" -> Locale("pt"); "hi" -> Locale("hi", "IN"); else -> Locale.ENGLISH }
            if (t.isLanguageAvailable(loc) >= TextToSpeech.LANG_AVAILABLE) t.language = loc else t.language = Locale.ENGLISH
            t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "kp")
        } catch (_: Exception) {}
    }
    fun stop() { try { tts?.stop() } catch (_: Exception) {} }

    fun vibrate(ms: Long) {
        try {
            val v = ctx.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)) else @Suppress("DEPRECATION") v.vibrate(ms)
        } catch (_: Exception) {}
    }

    fun beep() { try { val g = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 60); g.startTone(ToneGenerator.TONE_PROP_BEEP, 160); android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ g.release() }, 400) } catch (_: Exception) {} }
}
