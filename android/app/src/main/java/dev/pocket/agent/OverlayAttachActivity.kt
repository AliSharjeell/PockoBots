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
    private var mode = MODE_SCREENSHOT
    private var bot = ""
    private var state = ScreenshotPlan.IDLE

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        mode = intent.getStringExtra("mode") ?: MODE_SCREENSHOT
        bot = MobileOverlayService.preferredBot(this)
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
    }
}
