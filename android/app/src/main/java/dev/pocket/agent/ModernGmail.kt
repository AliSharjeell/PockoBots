package dev.pocket.agent

import android.content.Context
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.MailOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject

private const val GOOGLE_APP_PASSWORDS_URL = "https://myaccount.google.com/apppasswords"

data class GmailAccountItem(
    val id: String,
    val email: String,
    val displayName: String,
    val sentToday: Int,
    val status: String,
    val lastError: String
)

data class GmailMailItem(
    val id: String,
    val accountEmail: String,
    val direction: String,
    val fromEmail: String,
    val toEmail: String,
    val subject: String,
    val snippet: String,
    val botName: String,
    val time: Long
)

object ModernGmail {
    @JvmStatic
    fun create(context: Context, controller: GmailAccountsController): View = ComposeView(context).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            PockoTheme(darkTheme = AgentStyle.dark) {
                GmailAccountsScreen(
                    accounts = controller.accounts.value,
                    messages = controller.messages.value,
                    email = controller.email.value,
                    appPassword = controller.appPassword.value,
                    displayName = controller.displayName.value,
                    busy = controller.busy.value,
                    syncing = controller.syncing.value,
                    notice = controller.notice.value,
                    error = controller.error.value,
                    dark = AgentStyle.dark,
                    onEmail = { controller.email.value = it },
                    onAppPassword = { controller.appPassword.value = it },
                    onDisplayName = { controller.displayName.value = it },
                    onOpenAppPasswords = { controller.openAppPasswords() },
                    onAdd = { controller.addAccount() },
                    onTest = { controller.testAccount(it) },
                    onRemove = { controller.removeAccount(it) },
                    onSync = { controller.syncInbox() }
                )
            }
        }
    }
}

class GmailAccountsController(private val app: BotsActivity) {
    val accounts = mutableStateOf(emptyList<GmailAccountItem>())
    val messages = mutableStateOf(emptyList<GmailMailItem>())
    val email = mutableStateOf("")
    val appPassword = mutableStateOf("")
    val displayName = mutableStateOf("")
    val busy = mutableStateOf(false)
    val syncing = mutableStateOf(false)
    val notice = mutableStateOf("")
    val error = mutableStateOf("")

    fun load() {
        app.marketplaceRequest("GET", "/gmail/messages?limit=40", null, { value ->
            val obj = value as? JSONObject ?: return@marketplaceRequest
            accounts.value = parseAccounts(obj.optJSONArray("accounts"))
            messages.value = parseMessages(obj.optJSONArray("messages"))
        }, { msg ->
            if (!msg.isNullOrEmpty()) error.value = msg
        })
    }

    fun openAppPasswords() {
        app.openUrl(GOOGLE_APP_PASSWORDS_URL)
    }

    fun addAccount() {
        val addr = email.value.trim()
        val pass = appPassword.value.trim()
        val name = displayName.value.trim()
        if (addr.isEmpty() || pass.isEmpty()) {
            error.value = "Enter both your Gmail address and 16-character App Password."
            return
        }
        busy.value = true
        error.value = ""
        notice.value = ""
        app.marketplaceRequest(
            "POST",
            "/gmail/app-password",
            app.json("email", addr, "appPassword", pass, "displayName", name),
            {
                busy.value = false
                email.value = ""
                appPassword.value = ""
                displayName.value = ""
                notice.value = "Gmail connected. Every bot & Space can now read and send emails from $addr."
                load()
            },
            { msg ->
                busy.value = false
                error.value = msg ?: "Couldn't verify that Gmail App Password."
            }
        )
    }

    fun testAccount(addr: String) {
        error.value = ""
        notice.value = "Testing $addr…"
        app.marketplaceRequest(
            "POST",
            "/gmail/accounts/${AgentApi.encode(addr)}/test",
            app.json(),
            {
                notice.value = "$addr is connected and ready to send & read mail."
                load()
            },
            { msg ->
                notice.value = ""
                error.value = msg ?: "Connection test failed for $addr"
                load()
            }
        )
    }

    fun removeAccount(addr: String) {
        error.value = ""
        notice.value = ""
        app.marketplaceRequest(
            "DELETE",
            "/gmail/accounts/${AgentApi.encode(addr)}",
            null,
            {
                notice.value = "Removed $addr"
                load()
            },
            { msg ->
                error.value = msg ?: "Couldn't remove $addr"
            }
        )
    }

    fun syncInbox() {
        if (accounts.value.isEmpty()) {
            error.value = "Add a Gmail account first."
            return
        }
        syncing.value = true
        error.value = ""
        notice.value = ""
        app.marketplaceRequest(
            "POST",
            "/gmail/sync",
            app.json("limit", 12),
            { value ->
                syncing.value = false
                val res = value as? JSONObject
                val count = res?.optInt("syncedCount", 0) ?: 0
                val errs = res?.optJSONArray("errors")
                if (errs != null && errs.length() > 0) {
                    error.value = errs.optString(0)
                } else {
                    notice.value = if (count > 0) "Synced $count new inbox message(s)." else "Inbox is up to date."
                }
                load()
            },
            { msg ->
                syncing.value = false
                error.value = msg ?: "Couldn't sync Gmail inbox."
            }
        )
    }

    private fun parseAccounts(arr: JSONArray?): List<GmailAccountItem> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            GmailAccountItem(
                id = o.optString("id"),
                email = o.optString("email"),
                displayName = o.optString("displayName"),
                sentToday = o.optInt("sentToday", 0),
                status = o.optString("status", "ready"),
                lastError = o.optString("lastError")
            )
        }
    }

    private fun parseMessages(arr: JSONArray?): List<GmailMailItem> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            GmailMailItem(
                id = o.optString("id"),
                accountEmail = o.optString("accountEmail"),
                direction = o.optString("direction", "outbound"),
                fromEmail = o.optString("fromEmail"),
                toEmail = o.optString("toEmail"),
                subject = o.optString("subject", "(no subject)"),
                snippet = o.optString("snippet"),
                botName = o.optString("botName"),
                time = o.optLong("time", 0L)
            )
        }
    }
}

@Composable
private fun GmailField(
    value: String,
    placeholder: String,
    dark: Boolean,
    secret: Boolean = false,
    onChange: (String) -> Unit
) {
    var reveal by remember { mutableStateOf(false) }
    val bg = if (dark) Color(0xFF18181B) else Color(0xFFF4F4F5)
    val border = if (dark) Color(0xFF27272A) else Color(0xFFE4E4E7)
    val ink = if (dark) Color(0xFFFAFAFA) else Color(0xFF09090B)
    val subtle = if (dark) Color(0xFF71717A) else Color(0xFF94A3B8)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(11.dp))
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    color = subtle,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                visualTransformation = if (secret && !reveal) PasswordVisualTransformation() else VisualTransformation.None,
                cursorBrush = SolidColor(PockoColors.PrimaryBlue),
                textStyle = TextStyle(
                    color = ink,
                    fontSize = 13.sp,
                    fontFamily = if (secret) FontFamily.Monospace else null
                ),
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (secret) {
            Icon(
                imageVector = if (reveal) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                contentDescription = if (reveal) "Hide App Password" else "Show App Password",
                tint = subtle,
                modifier = Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { reveal = !reveal }
                    )
                    .padding(4.dp)
            )
        }
    }
}

@Composable
private fun GmailAccountsScreen(
    accounts: List<GmailAccountItem>,
    messages: List<GmailMailItem>,
    email: String,
    appPassword: String,
    displayName: String,
    busy: Boolean,
    syncing: Boolean,
    notice: String,
    error: String,
    dark: Boolean,
    onEmail: (String) -> Unit,
    onAppPassword: (String) -> Unit,
    onDisplayName: (String) -> Unit,
    onOpenAppPasswords: () -> Unit,
    onAdd: () -> Unit,
    onTest: (String) -> Unit,
    onRemove: (String) -> Unit,
    onSync: () -> Unit
) {
    val cardBg = if (dark) Color(0xFF111114) else Color(0xFFFFFFFF)
    val border = if (dark) Color(0xFF27272A) else Color(0xFFE4E4E7)
    val divider = if (dark) Color(0xFF202024) else Color(0xFFEAEAEF)
    val ink = if (dark) Color(0xFFFAFAFA) else Color(0xFF09090B)
    val muted = if (dark) Color(0xFFA1A1AA) else Color(0xFF71717A)
    val subtle = if (dark) Color(0xFF71717A) else Color(0xFF94A3B8)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Connect Gmail with App Password (Primary Method)
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(cardBg)
                    .border(1.dp, border, RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.MailOutline, contentDescription = null, tint = PockoColors.PrimaryBlue, modifier = Modifier.size(20.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Connect Gmail with App Password",
                            color = ink,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "No Google Cloud OAuth required. Add multiple Gmail accounts — bots read & send mail and auto-rotate across inboxes.",
                            color = muted,
                            fontSize = 12.sp
                        )
                    }
                }

                // Direct link to Google App Passwords (BuaBot style)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(11.dp))
                        .background(PockoColors.PrimaryBlue.copy(alpha = 0.13f))
                        .border(1.dp, PockoColors.PrimaryBlue.copy(alpha = 0.35f), RoundedCornerShape(11.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onOpenAppPasswords
                        )
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(Icons.Rounded.Key, contentDescription = null, tint = PockoColors.PrimaryBlue, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Open Google App Passwords",
                        color = PockoColors.PrimaryBlue,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.width(6.dp))
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, tint = PockoColors.PrimaryBlue, modifier = Modifier.size(14.dp))
                }

                Text(
                    text = "Step 1: Turn on 2-Step Verification in your Google Account → create an App Password → paste the 16 characters below.",
                    color = subtle,
                    fontSize = 11.sp
                )

                GmailField(
                    value = email,
                    placeholder = "you@gmail.com",
                    dark = dark,
                    onChange = onEmail
                )
                GmailField(
                    value = appPassword,
                    placeholder = "16-character Google App Password (abcd efgh ijkl mnop)",
                    dark = dark,
                    secret = true,
                    onChange = onAppPassword
                )
                GmailField(
                    value = displayName,
                    placeholder = "Sender display name (optional)",
                    dark = dark,
                    onChange = onDisplayName
                )

                Button(
                    onClick = onAdd,
                    enabled = !busy && email.isNotBlank() && appPassword.isNotBlank(),
                    shape = RoundedCornerShape(11.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PockoColors.PrimaryBlue,
                        disabledContainerColor = if (dark) Color(0xFF222227) else Color(0xFFE4E4E7)
                    ),
                    modifier = Modifier.fillMaxWidth().height(42.dp)
                ) {
                    Text(
                        text = if (busy) "Verifying with Gmail…" else "Add Gmail Account",
                        color = if (!busy && email.isNotBlank() && appPassword.isNotBlank()) Color.White else subtle,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                if (notice.isNotEmpty()) {
                    Text(text = notice, color = PockoColors.EmeraldReady, fontSize = 12.sp)
                }
                if (error.isNotEmpty()) {
                    Text(text = error, color = PockoColors.RoseAttention, fontSize = 12.sp)
                }
            }
        }

        // 2. Connected Gmail Accounts List
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(cardBg)
                    .border(1.dp, border, RoundedCornerShape(14.dp))
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Connected Gmail Accounts (${accounts.size})",
                        color = ink,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    if (accounts.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(PockoColors.EmeraldReady.copy(alpha = 0.14f))
                                .padding(horizontal = 7.dp, vertical = 2.dp)
                        ) {
                            Text("Read & Send", color = PockoColors.EmeraldReady, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                HorizontalDivider(color = divider, thickness = 1.dp)
                if (accounts.isEmpty()) {
                    Text(
                        text = "No Gmail accounts connected yet. Add one or more above and every bot & Space can send and read mail immediately.",
                        color = muted,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(14.dp)
                    )
                } else {
                    accounts.forEachIndexed { idx, acc ->
                        if (idx > 0) HorizontalDivider(color = divider, thickness = 1.dp)
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = if (acc.status == "error") PockoColors.RoseAttention else PockoColors.EmeraldReady,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = acc.email,
                                    color = ink,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val sub = buildString {
                                    if (acc.displayName.isNotEmpty()) append(acc.displayName).append(" · ")
                                    append("${acc.sentToday} sent today")
                                }
                                Text(text = sub, color = muted, fontSize = 11.5.sp)
                                if (acc.lastError.isNotEmpty()) {
                                    Text(text = acc.lastError, color = PockoColors.RoseAttention, fontSize = 11.sp, maxLines = 2)
                                }
                            }
                            Text(
                                text = "Test",
                                color = PockoColors.PrimaryBlue,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = { onTest(acc.email) }
                                    )
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            )
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "Remove ${acc.email}",
                                tint = subtle,
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = { onRemove(acc.email) }
                                    )
                                    .padding(5.dp)
                            )
                        }
                    }
                }
            }
        }

        // 3. Recent Sent & Synced Mail Activity
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(cardBg)
                    .border(1.dp, border, RoundedCornerShape(14.dp))
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Recent Mail (${messages.size})",
                        color = ink,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (dark) Color(0xFF1D1D22) else Color(0xFFF1F5F9))
                            .clickable(
                                enabled = !syncing,
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onSync
                            )
                            .padding(horizontal = 9.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Sync Gmail", tint = PockoColors.PrimaryBlue, modifier = Modifier.size(13.dp))
                        Text(
                            text = if (syncing) "Syncing…" else "Sync Inbox",
                            color = PockoColors.PrimaryBlue,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                HorizontalDivider(color = divider, thickness = 1.dp)
                if (messages.isEmpty()) {
                    Text(
                        text = "Sent bot emails and synced inbox replies appear here.",
                        color = muted,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(14.dp)
                    )
                } else {
                    messages.take(15).forEachIndexed { idx, msg ->
                        if (idx > 0) HorizontalDivider(color = divider, thickness = 1.dp)
                        val outbound = msg.direction == "outbound"
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Icon(
                                imageVector = if (outbound) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                                contentDescription = null,
                                tint = if (outbound) PockoColors.PrimaryBlue else PockoColors.EmeraldReady,
                                modifier = Modifier.padding(top = 2.dp).size(15.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = msg.subject,
                                    color = ink,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (outbound) "${msg.fromEmail} → ${msg.toEmail}" else "${msg.fromEmail} → ${msg.accountEmail}",
                                    color = subtle,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (msg.snippet.isNotEmpty()) {
                                    Text(
                                        text = msg.snippet,
                                        color = muted,
                                        fontSize = 11.5.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
