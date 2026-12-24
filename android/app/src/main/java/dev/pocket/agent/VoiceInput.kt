package dev.pocket.agent

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One spoken message, through the phone's own speech recognizer.
 *
 * The recognizer listens one time and stops. It is made for that one answer and it is released
 * after it, so nothing stays open and nothing listens in the background. A refused answer or a
 * missing service ends in one clear message, never in a loop.
 */
object VoiceInput {
    /** What one spoken message becomes. A Java caller can pass a lambda for it. */
    fun interface Heard {
        fun onHeard(text: String?, error: String?)
    }

    const val MESSAGE_UNAVAILABLE = "Speech recognition is not available on this phone. Install the Google app or use the keyboard mic."
    const val MESSAGE_DENIED = "Microphone permission is needed for speech. Allow it in Android app settings."
    const val MESSAGE_NOT_HEARD = "I did not hear that. Press the microphone and try again."

    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var timeoutTask: Runnable? = null

    /** Whether the phone has a recognizer at all. */
    @JvmStatic
    fun available(context: Context): Boolean = try {
        SpeechRecognizer.isRecognitionAvailable(context)
    } catch (error: Exception) {
        false
    }

    /**
     * Listens for one message.
     *
     * The answer is the recognised text, or the reason it did not work.
     */
    @JvmStatic
    fun listen(context: Context, language: String, done: Heard) {
        if (!available(context)) {
            done.onHeard(null, MESSAGE_UNAVAILABLE)
            return
        }
        release()
        val answered = AtomicBoolean(false)
        val speech = try {
            SpeechRecognizer.createSpeechRecognizer(context.applicationContext)
        } catch (error: Exception) {
            done.onHeard(null, MESSAGE_UNAVAILABLE)
            return
        }
        recognizer = speech
        val finish: (String?, String?) -> Unit = { text, error ->
            if (answered.compareAndSet(false, true)) {
                release()
                handler.post { done.onHeard(text, error) }
            }
        }
        speech.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onError(error: Int) {
                val message = when (error) {
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> MESSAGE_DENIED
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> MESSAGE_NOT_HEARD
                    else -> MESSAGE_UNAVAILABLE
                }
                finish(null, message)
            }
            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
                if (text.isNullOrEmpty()) finish(null, MESSAGE_NOT_HEARD) else finish(text, null)
            }
        })
        val chosenLanguage = language.trim().ifEmpty { VoicePlan.recognizerLanguage(Locale.getDefault().language) }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, chosenLanguage)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        try {
            speech.startListening(intent)
        } catch (error: Exception) {
            finish(null, MESSAGE_UNAVAILABLE)
            return
        }
        // A recognizer that never answers must not keep the button dead.
        val timeout = Runnable { finish(null, MESSAGE_NOT_HEARD) }
        timeoutTask = timeout
        handler.postDelayed(timeout, 30000)
    }

    /** Releases the recognizer and cancels any pending timeout. */
    @JvmStatic
    fun release() {
        timeoutTask?.let { handler.removeCallbacks(it) }
        timeoutTask = null
        val current = recognizer ?: return
        recognizer = null
        try { current.cancel() } catch (ignored: Exception) {}
        try { current.destroy() } catch (ignored: Exception) {}
    }
}
