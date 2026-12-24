package dev.pocket.agent

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color as AndroidColor
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONArray
import org.json.JSONObject

data class SpaceWidgetRowData(val label: String, val value: String)

data class SpaceWidgetCardData(
    val title: String,
    val headline: String,
    val subtitle: String,
    val badge: String,
    val accent: String,
    val progress: Int?,
    val items: List<SpaceWidgetRowData>
)

data class SpaceSummaryData(
    val id: String,
    val botId: String,
    val name: String,
    val icon: String,
    val accent: String,
    val description: String,
    val hasApp: Boolean,
    val hasWidget: Boolean,
    val version: Int,
    val widgetCard: SpaceWidgetCardData
)

data class SpaceStarterData(
    val id: String,
    val name: String,
    val icon: String,
    val accent: String,
    val description: String,
    val prompt: String
)

private val BuiltInSpaceStarters = listOf(
    SpaceStarterData(
        id = "calories",
        name = "Calorie Tracker",
        icon = "🍽️",
        accent = "#10B981",
        description = "Snap meal photos to log calories & macros",
        prompt = "Build me a sleek daily calorie & macro tracker Space with a calorie ring, today's meal log (with quick edit/delete), protein/carbs/fat bars, a Snap Meal photo button, and a matching Calorie Widget showing remaining calories. When I send a food photo or message, log it right away."
    ),
    SpaceStarterData(
        id = "namaz",
        name = "Namaz Times",
        icon = "🕌",
        accent = "#06B6D4",
        description = "Daily prayers, countdown & ringing calls",
        prompt = "Build me a clean Namaz Times Space showing all 5 daily prayers (Fajr, Dhuhr, Asr, Maghrib, Isha) with a live countdown to the next prayer, daily checkboxes, and a Next Prayer Widget. Ask or check my city, then schedule daily ringing calls (urgent: true) for each prayer time using schedule_reminder."
    ),
    SpaceStarterData(
        id = "cut-countdown",
        name = "Cut Countdown",
        icon = "🔥",
        accent = "#F59E0B",
        description = "Days left till cut ends + home widget",
        prompt = "Build me a Cut Countdown Space with a big days-remaining countdown, progress bar, daily weight check-in, and a Cut Countdown Widget I can pin to my home screen. Ask me my target end date and goal weight to personalize it."
    ),
    SpaceStarterData(
        id = "blank",
        name = "Blank Space",
        icon = "✨",
        accent = "#007AFF",
        description = "Build any custom mini-app from scratch",
        prompt = ""
    )
)

private fun parseAccentColor(hex: String, fallback: Color = PockoColors.PrimaryBlue): Color = try {
    Color(AndroidColor.parseColor(hex))
} catch (_: Exception) {
    fallback
}

private fun parseWidgetCard(json: JSONObject?, fallbackTitle: String, fallbackAccent: String): SpaceWidgetCardData {
    val rows = mutableListOf<SpaceWidgetRowData>()
    val items = json?.optJSONArray("items")
    if (items != null) {
        for (i in 0 until items.length()) {
            val row = items.optJSONObject(i) ?: continue
            rows.add(SpaceWidgetRowData(row.optString("label"), row.optString("value")))
        }
    }
    val progress = if (json != null && json.has("progress") && !json.isNull("progress")) {
        json.optInt("progress", 0).coerceIn(0, 100)
    } else null
    return SpaceWidgetCardData(
        title = json?.optString("title").orEmpty().ifEmpty { fallbackTitle },
        headline = json?.optString("headline").orEmpty().ifEmpty { "Ready to build" },
        subtitle = json?.optString("subtitle").orEmpty(),
        badge = json?.optString("badge").orEmpty(),
        accent = json?.optString("accent").orEmpty().ifEmpty { fallbackAccent },
        progress = progress,
        items = rows
    )
}

fun parseSpaceSummaries(array: JSONArray?): List<SpaceSummaryData> {
    if (array == null) return emptyList()
    return (0 until array.length()).mapNotNull { i ->
        val obj = array.optJSONObject(i) ?: return@mapNotNull null
        val id = obj.optString("id")
        if (id.isEmpty()) return@mapNotNull null
        val name = obj.optString("name", "Space")
        val accent = obj.optString("accent", "#007AFF")
        SpaceSummaryData(
            id = id,
            botId = obj.optString("botId"),
            name = name,
            icon = obj.optString("icon", "✨").ifEmpty { "✨" },
            accent = accent,
            description = obj.optString("description"),
            hasApp = obj.optBoolean("hasApp", false),
            hasWidget = obj.optBoolean("hasWidget", false),
            version = obj.optInt("version", 1),
            widgetCard = parseWidgetCard(obj.optJSONObject("widgetCard"), name, accent)
        )
    }
}

/** Main Spaces gallery screen shown on the Spaces tab. */
object ModernSpaces {
    @JvmStatic
    fun createGallery(
        context: Context,
        spacesJson: JSONArray?,
        dark: Boolean,
        onCreateBlank: Runnable,
        onCreateStarter: java.util.function.Consumer<String>,
        onOpenSpace: java.util.function.Consumer<String>,
        onDeleteSpace: java.util.function.Consumer<String>
    ): View = ComposeView(context).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        val initial = parseSpaceSummaries(spacesJson)
        setContent {
            PockoTheme(darkTheme = dark) {
                SpacesGalleryContent(
                    spaces = initial,
                    dark = dark,
                    onCreateBlank = { onCreateBlank.run() },
                    onCreateStarter = { onCreateStarter.accept(it) },
                    onOpenSpace = { onOpenSpace.accept(it) },
                    onDeleteSpace = { onDeleteSpace.accept(it) }
                )
            }
        }
    }
}

@Composable
private fun SpacesGalleryContent(
    spaces: List<SpaceSummaryData>,
    dark: Boolean,
    onCreateBlank: () -> Unit,
    onCreateStarter: (String) -> Unit,
    onOpenSpace: (String) -> Unit,
    onDeleteSpace: (String) -> Unit
) {
    val cardBg = if (dark) Color(0xFF111114) else Color(0xFFFFFFFF)
    val border = if (dark) Color(0xFF27272A) else Color(0xFFE4E4E7)
    val ink = if (dark) Color(0xFFFAFAFA) else Color(0xFF09090B)
    val muted = if (dark) Color(0xFFA1A1AA) else Color(0xFF71717A)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Hero CTA bar
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(
                        Brush.linearGradient(
                            if (dark) listOf(Color(0xFF141824), Color(0xFF111116))
                            else listOf(Color(0xFFEFF6FF), Color(0xFFFFFFFF))
                        )
                    )
                    .border(1.dp, border, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Mini-apps inside PockoBots",
                        color = ink,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = "Chat to build apps, snap photos to log data, schedule ringing calls, and pin custom widgets.",
                        color = muted,
                        fontSize = 12.sp
                    )
                }
                Spacer(Modifier.width(10.dp))
                Button(
                    onClick = onCreateBlank,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = PockoColors.PrimaryBlue),
                    contentPadding = PaddingValues(horizontal = 13.dp, vertical = 8.dp),
                    modifier = Modifier.height(38.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Create", color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // Quick starters
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "QUICK STARTERS",
                    color = muted,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(BuiltInSpaceStarters, key = { it.id }) { starter ->
                        val accent = parseAccentColor(starter.accent)
                        Column(
                            modifier = Modifier
                                .width(156.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(cardBg)
                                .border(1.dp, border, RoundedCornerShape(14.dp))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { onCreateStarter(starter.id) }
                                )
                                .padding(12.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(accent.copy(alpha = 0.16f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(text = starter.icon, fontSize = 17.sp)
                                }
                                Spacer(Modifier.weight(1f))
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = "Create ${starter.name}",
                                    tint = accent,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = starter.name,
                                color = ink,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = starter.description,
                                color = muted,
                                fontSize = 11.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // Your Spaces list
        item {
            Text(
                text = "YOUR SPACES (${spaces.size})",
                color = muted,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }

        if (spaces.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(cardBg)
                        .border(1.dp, border, RoundedCornerShape(16.dp))
                        .padding(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = PockoColors.PrimaryBlue,
                        modifier = Modifier.size(28.dp)
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "No Spaces yet",
                        color = ink,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Tap Create or a Quick Starter above to spin up your first interactive mini-app and home-screen widget.",
                        color = muted,
                        fontSize = 12.5.sp
                    )
                }
            }
        } else {
            items(spaces, key = { it.id }) { space ->
                val accent = parseAccentColor(space.accent)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(cardBg)
                        .border(1.dp, border, RoundedCornerShape(16.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { onOpenSpace(space.id) }
                        )
                        .padding(14.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(accent.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(text = space.icon, fontSize = 19.sp)
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = space.name,
                                    color = ink,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (space.hasApp) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(accent.copy(alpha = 0.15f))
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text("Live", color = accent, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                                if (space.hasWidget) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(if (dark) Color(0xFF222227) else Color(0xFFF1F5F9))
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text("Widget", color = muted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                            Text(
                                text = space.widgetCard.headline.ifEmpty { space.description },
                                color = muted,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "Delete ${space.name}",
                            tint = muted,
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { onDeleteSpace(space.id) }
                                )
                                .padding(5.dp)
                        )
                    }
                    if (space.widgetCard.progress != null) {
                        Spacer(Modifier.height(10.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(if (dark) Color(0xFF222227) else Color(0xFFE4E4E7))
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth((space.widgetCard.progress / 100f).coerceIn(0f, 1f))
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(accent)
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Top 50% live surface for an open Space:
 * - In Space mode: renders the interactive HTML/CSS/JS mini-app (or starter canvas if not yet built).
 * - In Widget mode: renders a realistic Home Screen widget preview (2x2 / 4x2) + Pin to Home Screen CTA.
 */
class SpaceCanvasView(
    context: Context,
    private val dark: Boolean,
    private val onDataFromWeb: java.util.function.Consumer<String>,
    private val onSendPrompt: java.util.function.Consumer<String>,
    private val onTakePhoto: Runnable,
    private val onPinWidget: java.util.function.Consumer<JSONObject>
) : FrameLayout(context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val spaceState = mutableStateOf<JSONObject?>(null)
    private val widgetModeState = mutableStateOf(false)
    private var webView: WebView? = null
    private var lastLoadedKey = ""
    private var lastDataJson = "{}"

    init {
        val compose = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                PockoTheme(darkTheme = dark) {
                    SpaceCanvasContent(
                        space = spaceState.value,
                        widgetMode = widgetModeState.value,
                        dark = dark,
                        onSendPrompt = { onSendPrompt.accept(it) },
                        onPinWidget = { onPinWidget.accept(it) },
                        webViewFactory = { ctx -> ensureWebView(ctx) }
                    )
                }
            }
        }
        addView(compose, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun setWidgetMode(widgetMode: Boolean) {
        if (widgetModeState.value != widgetMode) {
            widgetModeState.value = widgetMode
            lastLoadedKey = ""
            syncWebContent()
        }
    }

    fun bind(space: JSONObject?) {
        spaceState.value = space
        syncWebContent()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWebView(ctx: Context): WebView {
        webView?.let { return it }
        val wv = WebView(ctx).apply {
            setBackgroundColor(AndroidColor.TRANSPARENT)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            webChromeClient = WebChromeClient()
            webViewClient = WebViewClient()
            addJavascriptInterface(object {
                @JavascriptInterface
                fun getData(): String = lastDataJson

                @JavascriptInterface
                fun setData(json: String) {
                    lastDataJson = json
                    mainHandler.post { onDataFromWeb.accept(json) }
                }

                @JavascriptInterface
                fun sendToChat(text: String) {
                    mainHandler.post { onSendPrompt.accept(text) }
                }

                @JavascriptInterface
                fun takePhoto() {
                    mainHandler.post { onTakePhoto.run() }
                }
            }, "__PockoNativeBridge")
        }
        webView = wv
        syncWebContent()
        return wv
    }

    private fun syncWebContent() {
        val space = spaceState.value ?: return
        val wv = webView ?: return
        val isWidget = widgetModeState.value
        val html = if (isWidget) space.optString("widgetHtml") else space.optString("appHtml")
        val dataObj = space.optJSONObject("data") ?: JSONObject()
        val dataStr = dataObj.toString()
        lastDataJson = dataStr
        if (html.trim().isEmpty()) {
            lastLoadedKey = ""
            return
        }
        val key = (if (isWidget) "W:" else "A:") + html.hashCode() + ":" + html.length
        if (key == lastLoadedKey) {
            // Hot-sync data into the running Space app without reloading the WebView!
            val quoted = JSONObject.quote(dataStr)
            mainHandler.post {
                wv.evaluateJavascript("window.__pockoApplyData && window.__pockoApplyData($quoted);", null)
            }
            return
        }
        lastLoadedKey = key
        val wrapped = injectBridge(html, space, dataStr, dark)
        mainHandler.post {
            wv.loadDataWithBaseURL("https://space.pockobots.local/", wrapped, "text/html", "UTF-8", null)
        }
    }

    private fun injectBridge(rawHtml: String, space: JSONObject, dataStr: String, dark: Boolean): String {
        val quotedData = JSONObject.quote(dataStr)
        val quotedId = JSONObject.quote(space.optString("id"))
        val quotedName = JSONObject.quote(space.optString("name"))
        val theme = if (dark) "dark" else "light"
        val shim = """
            <script>
            (function(){
              var _data = {};
              try { _data = JSON.parse($quotedData); } catch(e) { _data = {}; }
              window.PockoSpace = {
                spaceId: $quotedId,
                name: $quotedName,
                theme: "$theme",
                getData: function(){
                  try {
                    if (window.__PockoNativeBridge) {
                      var fresh = window.__PockoNativeBridge.getData();
                      if (fresh) _data = JSON.parse(fresh);
                    }
                  } catch(e) {}
                  return _data;
                },
                setData: function(next){
                  _data = next || {};
                  try {
                    if (window.__PockoNativeBridge) {
                      window.__PockoNativeBridge.setData(JSON.stringify(_data));
                    }
                  } catch(e) {}
                },
                sendToChat: function(text){
                  if (window.__PockoNativeBridge && text) window.__PockoNativeBridge.sendToChat(String(text));
                },
                takePhoto: function(){
                  if (window.__PockoNativeBridge) window.__PockoNativeBridge.takePhoto();
                }
              };
              window.__pockoApplyData = function(raw){
                try { _data = JSON.parse(raw); } catch(e) { return; }
                if (typeof window.onPockoSpaceData === 'function') {
                  try { window.onPockoSpaceData(_data); } catch(e) {}
                }
                window.dispatchEvent(new CustomEvent('pockospace:data', { detail: _data }));
              };
            })();
            </script>
        """.trimIndent()
        val headIdx = rawHtml.indexOf("<head>", ignoreCase = true)
        return when {
            headIdx >= 0 -> rawHtml.substring(0, headIdx + 6) + shim + rawHtml.substring(headIdx + 6)
            rawHtml.contains("<html", ignoreCase = true) -> shim + rawHtml
            else -> "<!doctype html><html><head><meta name=\"viewport\" content=\"width=device-width,initial-scale=1,maximum-scale=1\">$shim</head><body style=\"margin:0;background:${if (dark) "#09090B" else "#F8FAFC"};color:${if (dark) "#FAFAFA" else "#09090B"};font-family:system-ui,-apple-system,sans-serif;\">$rawHtml</body></html>"
        }
    }

    fun destroyWebView() {
        webView?.destroy()
        webView = null
    }
}

@Composable
private fun SpaceCanvasContent(
    space: JSONObject?,
    widgetMode: Boolean,
    dark: Boolean,
    onSendPrompt: (String) -> Unit,
    onPinWidget: (JSONObject) -> Unit,
    webViewFactory: (Context) -> WebView
) {
    val cardBg = if (dark) Color(0xFF111114) else Color(0xFFFFFFFF)
    val border = if (dark) Color(0xFF27272A) else Color(0xFFE4E4E7)
    val ink = if (dark) Color(0xFFFAFAFA) else Color(0xFF09090B)
    val muted = if (dark) Color(0xFFA1A1AA) else Color(0xFF71717A)

    if (space == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(18.dp))
                .background(cardBg)
                .border(1.dp, border, RoundedCornerShape(18.dp)),
            contentAlignment = Alignment.Center
        ) {
            Text("Loading Space…", color = muted, fontSize = 13.sp)
        }
        return
    }

    val name = space.optString("name", "Space")
    val icon = space.optString("icon", "✨").ifEmpty { "✨" }
    val accentHex = space.optString("accent", "#007AFF")
    val accent = parseAccentColor(accentHex)
    val appHtml = space.optString("appHtml")
    val widgetHtml = space.optString("widgetHtml")
    val widgetCard = parseWidgetCard(space.optJSONObject("widgetCard"), name, accentHex)

    if (widgetMode) {
        var wideSize by remember { mutableStateOf(true) }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(18.dp))
                .background(if (dark) Color(0xFF0C0C0F) else Color(0xFFF1F5F9))
                .border(1.dp, border, RoundedCornerShape(18.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Widget toolbar: 2x2 / 4x2 toggle + Pin to Home Screen
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Rounded.Widgets, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
                Text(
                    text = "Widget Designer",
                    color = ink,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (dark) Color(0xFF18181C) else Color(0xFFE2E8F0))
                        .padding(2.dp)
                ) {
                    listOf(false to "2×2", true to "4×2").forEach { (isWide, label) ->
                        val active = wideSize == isWide
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (active) cardBg else Color.Transparent)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { wideSize = isWide }
                                )
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = label,
                                color = if (active) ink else muted,
                                fontSize = 11.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(PockoColors.PrimaryBlue)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { onPinWidget(space) }
                        )
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Rounded.PushPin, contentDescription = "Pin widget", tint = Color.White, modifier = Modifier.size(13.dp))
                    Text("Pin to Home", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            // Realistic home-screen widget preview frame
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                val frameModifier = Modifier
                    .then(if (wideSize) Modifier.fillMaxWidth() else Modifier.width(196.dp))
                    .fillMaxHeight(0.92f)
                    .clip(RoundedCornerShape(22.dp))
                    .background(cardBg)
                    .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(22.dp))

                if (widgetHtml.trim().isNotEmpty()) {
                    Box(modifier = frameModifier) {
                        AndroidView(
                            factory = { ctx -> webViewFactory(ctx) },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                } else {
                    // Crisp native preview matching SpaceAppWidgetProvider's Android RemoteViews!
                    Column(
                        modifier = frameModifier.padding(14.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(text = icon, fontSize = 15.sp)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = widgetCard.title,
                                    color = muted,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (widgetCard.badge.isNotEmpty()) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(accent.copy(alpha = 0.16f))
                                            .padding(horizontal = 7.dp, vertical = 2.dp)
                                    ) {
                                        Text(widgetCard.badge, color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                            Text(
                                text = widgetCard.headline,
                                color = ink,
                                fontSize = if (wideSize) 22.sp else 18.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (widgetCard.subtitle.isNotEmpty()) {
                                Text(
                                    text = widgetCard.subtitle,
                                    color = muted,
                                    fontSize = 12.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (widgetCard.progress != null) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .background(if (dark) Color(0xFF222227) else Color(0xFFE4E4E7))
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth((widgetCard.progress / 100f).coerceIn(0f, 1f))
                                            .fillMaxHeight()
                                            .clip(RoundedCornerShape(3.dp))
                                            .background(accent)
                                    )
                                }
                            }
                            if (widgetCard.items.isNotEmpty()) {
                                widgetCard.items.take(3).forEach { row ->
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(row.label, color = muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(row.value, color = ink, fontSize = 11.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            } else {
                                Text(
                                    text = "Chat below to customize this widget (e.g. \"make a countdown till my cut ends\")",
                                    color = muted,
                                    fontSize = 10.5.sp,
                                    maxLines = 2
                                )
                            }
                        }
                    }
                }
            }
        }
        return
    }

    // Space App Mode
    if (appHtml.trim().isNotEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(18.dp))
                .background(cardBg)
                .border(1.dp, border, RoundedCornerShape(18.dp))
        ) {
            AndroidView(
                factory = { ctx -> webViewFactory(ctx) },
                modifier = Modifier.fillMaxSize()
            )
        }
    } else {
        // Fresh Space empty state with one-tap builder prompts
        val ideas = listOf(
            "Make a calorie tracker where I snap meal pics and it logs daily calories & macros",
            "Make a Namaz times app that calls me whenever it's prayer time",
            "Make a countdown till my cut ends with a weight log & home widget"
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(18.dp))
                .background(
                    Brush.verticalGradient(
                        if (dark) listOf(Color(0xFF131520), Color(0xFF0E0F14))
                        else listOf(Color(0xFFF8FAFC), Color(0xFFFFFFFF))
                    )
                )
                .border(1.dp, border, RoundedCornerShape(18.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(text = icon, fontSize = 18.sp)
                }
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(name, color = ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Text("Describe what to build in the chat below", color = muted, fontSize = 11.5.sp)
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("TAP AN IDEA TO BUILD", color = muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                ideas.forEach { idea ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (dark) Color(0xFF1A1C26) else Color(0xFFF1F5F9))
                            .border(1.dp, border, RoundedCornerShape(10.dp))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { onSendPrompt(idea) }
                            )
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = idea,
                            color = ink,
                            fontSize = 12.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
