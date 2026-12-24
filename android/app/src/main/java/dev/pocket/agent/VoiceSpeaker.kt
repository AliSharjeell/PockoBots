package dev.pocket.agent

import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import java.util.Locale

/**
 * Speaks a bot reply with the phone's own voice.
 *
 * One engine is made once, and it is never made again to change language: every piece of a reply
 * takes its own voice on that engine, so a switch from Arabic to English has no wait. Only local
 * voices are used when the phone has them, so a reply is spoken without the network.
 *
 * Nothing is spoken unless the owner asks for it: a turn that came from the microphone, or the
 * speaker button on a message.
 */
object VoiceSpeaker {
    const val PREFS = "voice-settings"
    const val KEY_MUTE = "mute"
    const val KEY_RATE = "rate"
    const val KEY_LANGUAGE = "language"

    private var engine: TextToSpeech? = null
    private var ready = false
    private val voices = HashMap<String, android.speech.tts.Voice>()
    @Volatile private var speaking = false

    /** Starts the engine once, so the first reply is spoken at once. */
    @JvmStatic
    fun prepare(context: Context) {
        if (engine != null) return
        val app = context.applicationContext
        engine = TextToSpeech(app) { status ->
            if (status != TextToSpeech.SUCCESS) {
                ready = false
                return@TextToSpeech
            }
            val current = engine ?: return@TextToSpeech
            try {
                val choices = current.voices.orEmpty().mapNotNull { voice ->
                    val language = voice.locale?.language ?: return@mapNotNull null
                    VoicePlan.Choice(
                        name = voice.name ?: "",
                        language = language,
                        local = !voice.isNetworkConnectionRequired,
                        quality = voice.quality
                    )
                }
                for (language in listOf(VoicePlan.ARABIC, VoicePlan.ENGLISH, VoicePlan.FRENCH)) {
                    val best = VoicePlan.bestVoice(choices, language) ?: continue
                    val voice = current.voices.orEmpty().firstOrNull { it.name == best.name } ?: continue
                    voices[language] = voice
                }
                ready = true
            } catch (error: Exception) {
                ready = false
            }
        }
        engine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { speaking = true }
            override fun onDone(utteranceId: String?) { speaking = false }
            @Deprecated("The engine reports errors here on older phones")
            override fun onError(utteranceId: String?) { speaking = false }
        })
    }

    /** Whether a reply is being spoken now, for a play or stop button. */
    @JvmStatic
    fun isSpeaking(): Boolean = speaking

    /** Stops the voice at once. */
    @JvmStatic
    fun stop() {
        speaking = false
        try { engine?.stop() } catch (ignored: Exception) {}
    }

    /** Speaks a reply, or does nothing when the owner muted the voice. */
    @JvmStatic
    fun speak(context: Context, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val prefs = context.getSharedPreferences(PREFS, 0)
        if (prefs.getBoolean(KEY_MUTE, false)) return
        if (engine == null) prepare(context)
        val current = engine
        if (current == null || !ready) {
            Toast.makeText(context, "The voice is still starting. Try again in a moment.", Toast.LENGTH_LONG).show()
            return
        }
        val chosen = prefs.getString(KEY_LANGUAGE, VoicePlan.AUTOMATIC) ?: VoicePlan.AUTOMATIC
        val pieces = VoicePlan.withLanguage(VoicePlan.segment(clean), chosen)
        if (pieces.isEmpty()) return
        stop()
        current.setSpeechRate(VoicePlan.speechRate(prefs.getFloat(KEY_RATE, 1f)))
        var spoken = 0
        for ((index, piece) in pieces.withIndex()) {
            val voice = voices[piece.language]
            if (voice == null) continue
            val params = Bundle()
            params.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
            // The voice is set just before its own piece, on the same engine.
            current.voice = voice
            val queue = if (spoken == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            if (current.speak(piece.text, queue, params, "pocko-" + index) == TextToSpeech.SUCCESS) spoken++
        }
        if (spoken == 0) Toast.makeText(context, VoicePlan.MESSAGE_NO_VOICE, Toast.LENGTH_LONG).show()
    }

    /** The voice a language will use, for the Settings screen. */
    @JvmStatic
    fun voiceName(language: String): String = voices[language]?.name ?: ""

    /** The rate the phone speaks at, as a word, for the Settings screen. */
    @JvmStatic
    fun rateWord(context: Context): String {
        val rate = VoicePlan.speechRate(context.getSharedPreferences(PREFS, 0).getFloat(KEY_RATE, 1f))
        return String.format(Locale.US, "%.1f", rate)
    }
}
