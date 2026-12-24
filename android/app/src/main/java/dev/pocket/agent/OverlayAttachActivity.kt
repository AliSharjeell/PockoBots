package dev.pocket.agent

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File

/**
 * Takes a screenshot or picks a picture for the floating bot.
 *
 * The floating bot lives in a service, and Android shows the screen-capture consent dialog only to
 * an activity. This activity is the smallest one that can ask: it has no screen of its own, it
 * sends the picture to the preferred bot, and it closes.
 */
class OverlayAttachActivity : androidx.activity.ComponentActivity() {
    private lateinit var consent: androidx.activity.result.ActivityResultLauncher<Intent>
    private lateinit var picker: androidx.activity.result.ActivityResultLauncher<PickVisualMediaRequest>
    private lateinit var microphone: androidx.activity.result.ActivityResultLauncher<String>
    private var mode = MODE_SCREENSHOT
    private var bot = ""
    private var state = ScreenshotPlan.IDLE

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        mode = intent.getStringExtra("mode") ?: MODE_SCREENSHOT
        bot = MobileOverlayService.preferredBot(this)
        microphone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) listen() else refuse(VoiceInput.MESSAGE_DENIED)
        }
        consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val next = ScreenshotPlan.afterConsent(result.resultCode, result.data != null)
            state = next
            if (next != ScreenshotPlan.CAPTURING || result.data == null) {
                refuse(ScreenshotPlan.message(next) ?: ScreenshotPlan.MESSAGE_FAILED)
                return@registerForActivityResult
            }
            capture(result.resultCode, result.data!!)
        }
        picker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri == null) {
                finish()
                return@registerForActivityResult
            }
            send(try {
                FileAttachments.read(this, uri)
            } catch (error: Exception) {
                refuse(error.message ?: "That picture could not be read")
                return@registerForActivityResult
            })
        }
        if (saved != null) return
        if (bot.isEmpty()) {
            refuse("Open a bot once, then the floating bot can send a picture")
            return
        }
        if (mode == MODE_VOICE) {
            // The microphone is asked for once, and only because the owner pressed the button.
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                microphone.launch(android.Manifest.permission.RECORD_AUDIO)
            } else {
                listen()
            }
            return
        }
        if (mode == MODE_IMAGE) {
            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } else {
            state = ScreenshotPlan.ASKING
            try {
                consent.launch(ScreenGrabber.requestIntent(this))
            } catch (error: Exception) {
                refuse("This phone does not allow screenshots")
            }
        }
    }

    /** One spoken message: the words go to the bot, and its answer is read aloud. */
    private fun listen() {
        if (!VoiceInput.available(this)) {
            refuse(VoiceInput.MESSAGE_UNAVAILABLE)
            return
        }
        VoiceInput.listen(this, VoicePlan.recognizerLanguage(java.util.Locale.getDefault().language)) { text, error ->
            if (text == null) refuse(error ?: VoiceInput.MESSAGE_NOT_HEARD) else sendVoice(text)
        }
    }

    private fun sendVoice(text: String) {
        val token = try {
            JSONTokener(Io.text(File(filesDir, "state/token.json"))).nextValue() as String
        } catch (error: Exception) {
            ""
        }
        if (token.isEmpty()) {
            refuse("The app is still starting. Try again in a moment")
            return
        }
        val api = AgentApi(token)
        Thread({
            try {
                val before = lastAnswer(api)
                api.request("POST", "/bots/$bot/messages", JSONObject().put("text", text))
                // The answer is spoken as soon as it arrives, and this window closes after it.
                val deadline = System.currentTimeMillis() + 90000
                while (System.currentTimeMillis() < deadline) {
                    Thread.sleep(700)
                    val answer = lastAnswer(api)
                    if (answer.isNotEmpty() && answer != before) {
                        runOnUiThread {
                            VoiceSpeaker.speak(this, answer)
                            finish()
                        }
                        return@Thread
                    }
                }
                runOnUiThread { finish() }
            } catch (error: Exception) {
                runOnUiThread { refuse("Couldn't send: ${error.message}") }
            }
        }).start()
    }

    /** The last words of the bot, so a new answer can be told apart from the old one. */
    private fun lastAnswer(api: AgentApi): String {
        return try {
            val state = api.get("/bots/$bot") as JSONObject
            val messages = state.optJSONArray("messages") ?: return ""
            for (index in messages.length() - 1 downTo 0) {
                val message = messages.optJSONObject(index) ?: continue
                if (message.optString("role") == "assistant") return message.optString("text")
            }
            ""
        } catch (error: Exception) {
            ""
        }
    }

    private fun capture(resultCode: Int, data: Intent) {
        // Android 14 asks for a foreground service of the media-projection type while the screen
        // is captured. It is stopped as soon as the picture exists.
        if (Build.VERSION.SDK_INT >= 34) startForegroundService(Intent(this, ScreenCaptureService::class.java))
        ScreenGrabber.capture(this, resultCode, data) { bitmap ->
            if (Build.VERSION.SDK_INT >= 34) stopService(Intent(this, ScreenCaptureService::class.java))
            val shot = bitmap?.let { FileAttachments.fromBitmap(it, "screenshot") }
            bitmap?.recycle()
            state = ScreenshotPlan.afterCapture(shot != null)
            if (shot == null) refuse(ScreenshotPlan.MESSAGE_FAILED) else send(shot)
        }
    }

    /** The message a picture is sent in. It uses the same attachment path as a picked file. */
    private fun send(file: PendingAttachment) {
        if (bot.isEmpty()) {
            refuse("Open a bot once, then the floating bot can send a picture")
            return
        }
        val token = try {
            JSONTokener(Io.text(File(filesDir, "state/token.json"))).nextValue() as String
        } catch (error: Exception) {
            ""
        }
        if (token.isEmpty()) {
            refuse("The app is still starting. Try again in a moment")
            return
        }
        val text = if (mode == MODE_SCREENSHOT) "Screenshot" else "Picture"
        val body = JSONObject().put("text", text).put("attachments", FileAttachments.toJson(listOf(file)))
        val api = AgentApi(token)
        Thread({
            try {
                api.request("POST", "/bots/$bot/messages", body)
                runOnUiThread { done("Sent to the bot") }
            } catch (error: Exception) {
                runOnUiThread { refuse("Couldn't send: ${error.message}") }
            }
        }).start()
    }

    private fun refuse(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun done(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        finish()
    }

    companion object {
        const val MODE_SCREENSHOT = "screenshot"
        const val MODE_IMAGE = "image"
        const val MODE_VOICE = "voice"
    }
}
