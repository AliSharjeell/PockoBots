package dev.pocket.agent

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File

/**
 * Takes a screenshot, picks a picture, or captures a voice turn for the floating bot.
 *
 * The floating bot lives in a service, and Android shows the screen-capture consent dialog only to
 * an activity. This translucent activity closes as soon as input is collected so it never blocks
 * touches on underlying apps while waiting for a bot reply.
 */
class OverlayAttachActivity : androidx.activity.ComponentActivity() {
    private lateinit var consent: androidx.activity.result.ActivityResultLauncher<Intent>
    private lateinit var picker: androidx.activity.result.ActivityResultLauncher<PickVisualMediaRequest>
    private lateinit var microphone: androidx.activity.result.ActivityResultLauncher<String>
    private var mode = MODE_SCREENSHOT
    private var bot = ""

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        mode = intent.getStringExtra("mode") ?: MODE_SCREENSHOT
        bot = MobileOverlayService.preferredBot(this)
        microphone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) listen() else refuse(VoiceInput.MESSAGE_DENIED)
        }
        consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val next = ScreenshotPlan.afterConsent(result.resultCode, result.data != null)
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
            val appContext = applicationContext
            val targetBot = bot
            val currentMode = mode
            finish()
            Thread({
                try {
                    val file = FileAttachments.read(appContext, uri)
                    sendInBackground(appContext, targetBot, currentMode, file)
                } catch (error: Exception) {
                    toast(appContext, error.message ?: "That picture could not be read", Toast.LENGTH_LONG)
                }
            }).start()
        }
        if (saved != null) return
        if (bot.isEmpty()) {
            refuse("Open a bot once, then the floating bot can send a picture")
            return
        }
        if (mode == MODE_VOICE) {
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
            try {
                consent.launch(ScreenGrabber.requestIntent(this))
            } catch (error: Exception) {
                refuse("This phone does not allow screenshots")
            }
        }
    }

    override fun onDestroy() {
        VoiceInput.release()
        super.onDestroy()
    }

    /** One spoken message: the words go to the bot, and its answer is read aloud. */
    private fun listen() {
        if (!VoiceInput.available(this)) {
            refuse(VoiceInput.MESSAGE_UNAVAILABLE)
            return
        }
        VoiceSpeaker.prepare(applicationContext)
        VoiceInput.listen(applicationContext, VoicePlan.recognizerLanguage(java.util.Locale.getDefault().language)) { text, error ->
            if (text == null) refuse(error ?: VoiceInput.MESSAGE_NOT_HEARD) else sendVoice(text)
        }
    }

    private fun sendVoice(text: String) {
        val appContext = applicationContext
        val targetBot = bot
        val token = readToken(appContext)
        if (token.isEmpty()) {
            refuse("The app is still starting. Try again in a moment")
            return
        }
        // Close this translucent activity immediately so touches on underlying apps are never blocked
        // while the bot generates its reply.
        finish()
        VoiceSpeaker.prepare(appContext)
        val api = AgentApi(token)
        Thread({
            try {
                val before = lastAnswer(api, targetBot)
                api.request("POST", "/bots/$targetBot/messages", JSONObject().put("text", text))
                val deadline = System.currentTimeMillis() + 90000
                while (System.currentTimeMillis() < deadline) {
                    Thread.sleep(700)
                    val answer = lastAnswer(api, targetBot)
                    if (answer.isNotEmpty() && answer != before) {
                        Handler(Looper.getMainLooper()).post {
                            VoiceSpeaker.speak(appContext, answer)
                        }
                        return@Thread
                    }
                }
            } catch (error: Exception) {
                toast(appContext, "Couldn't send: ${error.message}", Toast.LENGTH_LONG)
            }
        }).start()
    }

    private fun capture(resultCode: Int, data: Intent) {
        val appContext = applicationContext
        val targetBot = bot
        val currentMode = mode
        // Start the media-projection FGS first and wait until startForeground() has run before
        // calling getMediaProjection().
        ScreenCaptureService.startAndThen(this) {
            ScreenGrabber.capture(this, resultCode, data) { bitmap ->
                ScreenCaptureService.stop(this)
                if (bitmap == null) {
                    refuse(ScreenshotPlan.MESSAGE_FAILED)
                    return@capture
                }
                finish()
                Thread({
                    val shot = try { FileAttachments.fromBitmap(bitmap, "screenshot") } finally { bitmap.recycle() }
                    if (shot == null) {
                        toast(appContext, ScreenshotPlan.MESSAGE_FAILED, Toast.LENGTH_LONG)
                    } else {
                        sendInBackground(appContext, targetBot, currentMode, shot)
                    }
                }).start()
            }
        }
    }

    private fun refuse(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }

    companion object {
        const val MODE_SCREENSHOT = "screenshot"
        const val MODE_IMAGE = "image"
        const val MODE_VOICE = "voice"

        private fun toast(context: android.content.Context, message: String, length: Int) {
            Handler(Looper.getMainLooper()).post { Toast.makeText(context, message, length).show() }
        }

        private fun readToken(context: android.content.Context): String = try {
            JSONTokener(Io.text(File(context.filesDir, "state/token.json"))).nextValue() as String
        } catch (error: Exception) {
            ""
        }

        private fun lastAnswer(api: AgentApi, bot: String): String {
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

        private fun sendInBackground(context: android.content.Context, bot: String, mode: String, file: PendingAttachment) {
            val token = readToken(context)
            if (token.isEmpty()) {
                toast(context, "The app is still starting. Try again in a moment", Toast.LENGTH_LONG)
                return
            }
            val text = if (mode == MODE_SCREENSHOT) "Screenshot" else "Picture"
            val body = JSONObject().put("text", text).put("attachments", FileAttachments.toJson(listOf(file)))
            try {
                AgentApi(token).request("POST", "/bots/$bot/messages", body)
                toast(context, "Sent to the bot", Toast.LENGTH_SHORT)
            } catch (error: Exception) {
                toast(context, "Couldn't send: ${error.message}", Toast.LENGTH_LONG)
            }
        }
    }
}
