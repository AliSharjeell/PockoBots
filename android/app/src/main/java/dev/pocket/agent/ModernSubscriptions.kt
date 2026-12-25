package dev.pocket.agent

import android.content.Context
import android.view.View
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject

/** One model a provider can run. */
data class SubscriptionModelData(
    val id: String,
    val name: String,
    val description: String,
    val vision: Boolean = false,
    val isCustom: Boolean = false
)

/** One vendor CLI, with the state of its install and the models it offers. */
data class SubscriptionProviderData(
    val id: String,
    val name: String,
    val supported: Boolean,
    val reason: String,
    val installed: Boolean,
    val authenticated: Boolean,
    val signInRequired: Boolean = true,
    /** False while the CLI has not said yet whether it is signed in. */
    val signInKnown: Boolean = true,
    val version: String,
    val docs: String,
    val models: List<SubscriptionModelData>,
    val modelSource: String,
    /** True when the OpenCode CLI holds an OpenRouter key, so its Auto models are offered. */
    val openrouterConfigured: Boolean = false,
    val installing: Boolean = false,
    val installOutput: String = "",
    val installFailed: Boolean = false
)

/** A provider's mark and the colour it is painted in. */
data class ProviderBrand(val icon: Int, val mark: Color)

/** One limit window a provider reported, such as its five-hour window or its weekly one. */
data class UsageWindowData(
    val label: String,
    val usedPercent: Double,
    val windowDurationMins: Int?,
    /** When the window fills up again, in unix seconds. */
    val resetsAt: Long?
)

/** The plan limits a provider reported, or the reason it reported none. */
data class ProviderUsageData(
    val providerId: String,
    val providerName: String,
    val reported: Boolean,
    val windows: List<UsageWindowData>,
    val note: String
)

/** T3 Code / BuaBot zinc palette for the Providers settings view. */
private object T3Palette {
    fun card(dark: Boolean) = if (dark) Color(0xFF111114) else Color(0xFFFFFFFF)
    fun cardElevated(dark: Boolean) = if (dark) Color(0xFF18181C) else Color(0xFFF4F4F5)
    fun cardSelected(dark: Boolean) = if (dark) Color(0xFF1C1C22) else Color(0xFFF1F5F9)
    fun input(dark: Boolean) = if (dark) Color(0xFF18181B) else Color(0xFFF4F4F5)
    fun terminal(dark: Boolean) = if (dark) Color(0xFF0A0A0D) else Color(0xFFF8FAFC)
    fun border(dark: Boolean) = if (dark) Color(0xFF27272A) else Color(0xFFE4E4E7)
    fun divider(dark: Boolean) = if (dark) Color(0xFF202024) else Color(0xFFEAEAEF)
    fun ink(dark: Boolean) = if (dark) Color(0xFFFAFAFA) else Color(0xFF09090B)
    fun muted(dark: Boolean) = if (dark) Color(0xFFA1A1AA) else Color(0xFF71717A)
    fun subtle(dark: Boolean) = if (dark) Color(0xFF71717A) else Color(0xFF94A3B8)
    fun chipBg(dark: Boolean) = if (dark) Color(0xFF222227) else Color(0xFFF1F5F9)
}

/**
 * The colour of a provider's mark.
 *
 * A provider that has a colour of its own is painted in it. The rest are painted in white, or in
 * the dark zinc of the light theme, so a mark reads the same way in both themes.
 */
fun providerBrand(id: String, dark: Boolean): ProviderBrand {
    val ink = if (dark) Color(0xFFFFFFFF) else Color(0xFF18181B)
    return when (id) {
        "codex" -> ProviderBrand(R.drawable.brand_codex, ink)
        "claude" -> ProviderBrand(R.drawable.brand_claude, Color(0xFFD97757))
        "gemini" -> ProviderBrand(R.drawable.brand_gemini, Color(0xFF8E75B2))
        "grok" -> ProviderBrand(R.drawable.brand_grok, ink)
        "opencode" -> ProviderBrand(R.drawable.brand_opencode, ink)
        "cursor" -> ProviderBrand(R.drawable.brand_cursor, ink)
        else -> ProviderBrand(R.drawable.phosphor_terminal_window_regular, ink)
    }
}

private fun isFree(model: SubscriptionModelData): Boolean =
    model.name.contains("free", ignoreCase = true) || model.id.contains("free", ignoreCase = true)

private fun isFlagship(model: SubscriptionModelData): Boolean {
    val slug = model.id.lowercase()
    return slug.contains("astra") || slug.contains("opus") || slug.contains("neon") ||
        slug.contains("6.2-sol") || slug.contains("grok-4.6") && !slug.contains("fast")
}

private fun isFast(model: SubscriptionModelData): Boolean {
    val slug = model.id.lowercase()
    return slug.contains("luna") || slug.contains("flash") || slug.contains("haiku") ||
        slug.contains("hydrogen") || slug.contains("fast") || slug.contains("composer")
}

private fun customModelPlaceholder(providerId: String): String = when (providerId) {
    "codex" -> "gpt-6.3-astra"
    "claude" -> "claude-opus-5-5"
    "gemini" -> "gemini-4-neon"
    "grok" -> "grok-4.6"
    "cursor" -> "composer-2.5"
    "opencode" -> "openai/gpt-6.3-astra"
    else -> "model-slug"
}

private fun shortVersion(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    if (trimmed.startsWith("WARNING", ignoreCase = true) || trimmed.startsWith("ERROR", ignoreCase = true)) return ""
    val match = Regex("""v?\d+\.\d+(?:\.\d+)?""").find(trimmed) ?: return ""
    return match.value.let { if (it.startsWith("v")) it else "v$it" }
}

private fun shortStatus(provider: SubscriptionProviderData): String = when {
    !provider.supported -> "Unavailable"
    provider.installing -> "Installing"
    !provider.installed -> "Not installed"
    provider.authenticated -> "Signed in"
    !provider.signInRequired -> "Free models"
    !provider.signInKnown -> "Checking"
    else -> "Sign in"
}

/** What a provider is doing right now, said honestly. */
private fun statusLine(provider: SubscriptionProviderData): String = when {
    !provider.supported -> "Not available on this phone"
    provider.installing -> "Installing on this phone…"
    !provider.installed -> "Not installed on this phone"
    provider.authenticated -> if (provider.version.isEmpty()) "Authenticated" else "Authenticated · ${shortVersion(provider.version)}"
    !provider.signInRequired -> if (provider.version.isEmpty()) "Ready · free models" else "Ready ${shortVersion(provider.version)} · free models"
    !provider.signInKnown -> if (provider.version.isEmpty()) "Installed · checking status" else "Installed ${shortVersion(provider.version)} · checking"
    else -> "Installed · sign-in required"
}

private fun statusColor(provider: SubscriptionProviderData, dark: Boolean): Color = when {
    !provider.supported -> T3Palette.subtle(dark)
    provider.installing -> PockoColors.AmberWorking
    provider.installed && provider.authenticated -> PockoColors.EmeraldReady
    provider.installed && !provider.signInRequired -> PockoColors.EmeraldReady
    provider.installed -> PockoColors.AmberWorking
    else -> T3Palette.subtle(dark)
}

private fun formatCheckedAt(checkedAtMs: Long, nowMs: Long): String {
    if (checkedAtMs <= 0L) return "Refresh"
    val seconds = ((nowMs - checkedAtMs) / 1000L).coerceAtLeast(0L)
    return when {
        seconds < 15 -> "Checked just now"
        seconds < 60 -> "Checked ${seconds}s ago"
        seconds < 3600 -> "Checked ${seconds / 60}m ago"
        else -> "Checked ${seconds / 3600}h ago"
    }
}

/** A placeholder block that shines while the real content is on its way. */
@Composable
private fun ShimmerBlock(dark: Boolean, shape: RoundedCornerShape, modifier: Modifier = Modifier) {
    val shift = rememberInfiniteTransition(label = "skeleton").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart),
        label = "shift"
    )
    val base = if (dark) Color(0xFF1A1A20) else Color(0xFFE4E4E7)
    val shine = if (dark) Color(0xFF27272F) else Color(0xFFF4F4F5)
    val start = shift.value * 420f - 210f
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(base, shine, base),
                    start = Offset(start, 0f),
                    end = Offset(start + 210f, 0f)
                )
            )
    )
}

@Composable
private fun SubscriptionsSkeleton(dark: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            repeat(3) {
                ShimmerBlock(dark, RoundedCornerShape(12.dp), Modifier.width(120.dp).height(62.dp))
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(T3Palette.card(dark))
                .border(1.dp, T3Palette.border(dark), RoundedCornerShape(14.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ShimmerBlock(dark, RoundedCornerShape(8.dp), Modifier.size(24.dp))
                Spacer(Modifier.width(10.dp))
                ShimmerBlock(dark, RoundedCornerShape(6.dp), Modifier.width(110.dp).height(16.dp))
            }
            ShimmerBlock(dark, RoundedCornerShape(8.dp), Modifier.fillMaxWidth().height(38.dp))
            repeat(4) { idx ->
                ShimmerBlock(dark, RoundedCornerShape(6.dp), Modifier.width((190 - idx * 20).dp).height(14.dp))
            }
        }
    }
}

@Composable
private fun ProviderMark(provider: SubscriptionProviderData, size: Int, dark: Boolean) {
    val brand = providerBrand(provider.id, dark)
    Icon(
        painter = painterResource(brand.icon),
        contentDescription = provider.name,
        tint = brand.mark,
        modifier = Modifier.size(size.dp)
    )
}

@Composable
private fun T3Badge(
    label: String,
    textColor: Color,
    backgroundColor: Color,
    monospace: Boolean = false
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(backgroundColor)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 10.sp,
            fontFamily = if (monospace) FontFamily.Monospace else null,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun T3FilterField(
    value: String,
    placeholder: String,
    dark: Boolean,
    onChange: (String) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(T3Palette.input(dark))
            .border(1.dp, T3Palette.border(dark), RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = T3Palette.subtle(dark),
            modifier = Modifier.size(16.dp)
        )
        Spacer(Modifier.width(8.dp))
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    color = T3Palette.subtle(dark),
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                cursorBrush = SolidColor(PockoColors.PrimaryBlue),
                textStyle = TextStyle(
                    color = T3Palette.ink(dark),
                    fontSize = 13.sp
                ),
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (value.isNotEmpty()) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Clear filter",
                tint = T3Palette.subtle(dark),
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { onChange("") }
                    )
                    .padding(3.dp)
            )
        }
    }
}

@Composable
private fun T3CustomModelDrawer(
    providerId: String,
    value: String,
    dark: Boolean,
    onChange: (String) -> Unit,
    onAdd: (String) -> Unit,
    onCancel: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(T3Palette.cardElevated(dark))
            .border(1.dp, T3Palette.border(dark), RoundedCornerShape(10.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "Add a model slug not listed by the CLI yet",
            color = T3Palette.muted(dark),
            fontSize = 11.sp
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(38.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(T3Palette.input(dark))
                    .border(1.dp, T3Palette.border(dark), RoundedCornerShape(9.dp))
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = customModelPlaceholder(providerId),
                        color = T3Palette.subtle(dark),
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onChange,
                    singleLine = true,
                    cursorBrush = SolidColor(PockoColors.PrimaryBlue),
                    textStyle = TextStyle(
                        color = T3Palette.ink(dark),
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Button(
                onClick = { onAdd(value.trim()) },
                enabled = value.isNotBlank(),
                shape = RoundedCornerShape(9.dp),
                colors = ButtonDefaults.buttonColors(containerColor = PockoColors.PrimaryBlue),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                modifier = Modifier.height(38.dp)
            ) {
                Text("Add", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onCancel
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Cancel",
                    tint = T3Palette.muted(dark),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

/**
 * T3-style secret environment field for OpenRouter on OpenCode.
 * The key is handed to the vendor CLI and never copied into PockoBots settings.
 */
@Composable
private fun T3SecretField(
    value: String,
    placeholder: String,
    action: String,
    dark: Boolean,
    onChange: (String) -> Unit,
    onSave: () -> Unit
) {
    var reveal by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .weight(1f)
                .height(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(T3Palette.input(dark))
                .border(1.dp, T3Palette.border(dark), RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        color = T3Palette.subtle(dark),
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onChange,
                    singleLine = true,
                    visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
                    cursorBrush = SolidColor(PockoColors.PrimaryBlue),
                    textStyle = TextStyle(
                        color = T3Palette.ink(dark),
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Icon(
                imageVector = if (reveal) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                contentDescription = if (reveal) "Hide key" else "Reveal key",
                tint = T3Palette.subtle(dark),
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { reveal = !reveal }
                    )
                    .padding(4.dp)
            )
        }
        Button(
            onClick = onSave,
            enabled = value.isNotBlank(),
            shape = RoundedCornerShape(10.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = PockoColors.PrimaryBlue.copy(alpha = 0.16f),
                disabledContainerColor = T3Palette.chipBg(dark)
            ),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
            modifier = Modifier.height(40.dp)
        ) {
            Text(
                text = action,
                color = if (value.isNotBlank()) PockoColors.PrimaryBlue else T3Palette.subtle(dark),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

/** T3-style compact model row with star favorite, monospace slug, capability pills, and one-tap select. */
@Composable
private fun T3ModelRow(
    model: SubscriptionModelData,
    selected: Boolean,
    isActive: Boolean,
    isFavorite: Boolean,
    dark: Boolean,
    onSelect: () -> Unit,
    onToggleFavorite: () -> Unit,
    onRemoveCustom: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) T3Palette.cardSelected(dark) else Color.Transparent)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onSelect
            )
            .padding(horizontal = 8.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarOutline,
            contentDescription = if (isFavorite) "Remove from favorites" else "Add to favorites",
            tint = if (isFavorite) PockoColors.AmberWorking else T3Palette.subtle(dark),
            modifier = Modifier
                .size(26.dp)
                .clip(CircleShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onToggleFavorite
                )
                .padding(4.dp)
        )
        Spacer(Modifier.width(6.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = model.name,
                    color = T3Palette.ink(dark),
                    fontSize = 14.sp,
                    fontWeight = if (selected || isActive) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (isActive) {
                    T3Badge(
                        label = "Active",
                        textColor = PockoColors.EmeraldReady,
                        backgroundColor = PockoColors.EmeraldReady.copy(alpha = 0.14f)
                    )
                }
                if (model.isCustom) {
                    T3Badge(
                        label = "Custom",
                        textColor = PockoColors.PrimaryBlue,
                        backgroundColor = PockoColors.PrimaryBlue.copy(alpha = 0.14f)
                    )
                } else if (isFree(model)) {
                    T3Badge(
                        label = "Free",
                        textColor = PockoColors.EmeraldReady,
                        backgroundColor = PockoColors.EmeraldReady.copy(alpha = 0.12f)
                    )
                } else if (isFlagship(model)) {
                    T3Badge(
                        label = "Flagship",
                        textColor = if (dark) Color(0xFFC4B5FD) else Color(0xFF6D28D9),
                        backgroundColor = if (dark) Color(0xFF4C1D95).copy(alpha = 0.35f) else Color(0xFFEDE9FE)
                    )
                } else if (isFast(model)) {
                    T3Badge(
                        label = "Fast",
                        textColor = T3Palette.muted(dark),
                        backgroundColor = T3Palette.chipBg(dark)
                    )
                }
                if (model.vision) {
                    T3Badge(
                        label = "Vision",
                        textColor = if (dark) Color(0xFF67E8F9) else Color(0xFF0E7490),
                        backgroundColor = if (dark) Color(0xFF164E63).copy(alpha = 0.4f) else Color(0xFFCFFAFE)
                    )
                }
            }
            if (model.name != model.id && model.id != "default" && model.id != "auto") {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = model.id,
                    color = T3Palette.subtle(dark),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (model.description.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = model.description,
                    color = T3Palette.muted(dark),
                    fontSize = 11.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        if (onRemoveCustom != null) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Remove custom model",
                tint = T3Palette.subtle(dark),
                modifier = Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onRemoveCustom
                    )
                    .padding(5.dp)
            )
            Spacer(Modifier.width(4.dp))
        }
        Box(
            modifier = Modifier
                .size(20.dp)
                .clip(CircleShape)
                .background(if (selected) PockoColors.PrimaryBlue else Color.Transparent)
                .border(
                    width = 1.5.dp,
                    color = if (selected) PockoColors.PrimaryBlue else T3Palette.border(dark),
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(13.dp)
                )
            }
        }
    }
}

private fun usageTone(used: Double, dark: Boolean): Color = when {
    used >= 90 -> PockoColors.RoseAttention
    used >= 70 -> PockoColors.AmberWorking
    else -> if (dark) Color(0xFF60A5FA) else PockoColors.PrimaryBlue
}

private fun resetsIn(resetsAt: Long?): String? {
    if (resetsAt == null || resetsAt <= 0) return null
    val minutes = (resetsAt * 1000 - System.currentTimeMillis()) / 60000
    if (minutes <= 0) return null
    val days = minutes / (60 * 24)
    val hours = (minutes % (60 * 24)) / 60
    return when {
        days > 0 -> "${days}d ${hours}h left"
        hours > 0 -> "${hours}h ${minutes % 60}m left"
        else -> "${minutes % 60}m left"
    }
}

private fun resetsAtText(resetsAt: Long?): String? {
    if (resetsAt == null || resetsAt <= 0) return null
    val format = java.text.SimpleDateFormat("d MMM, HH:mm", java.util.Locale.getDefault())
    return format.format(java.util.Date(resetsAt * 1000))
}

@Composable
private fun UsageSection(
    usage: ProviderUsageData,
    loading: Boolean,
    dark: Boolean,
    onRefresh: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(T3Palette.card(dark))
            .border(1.dp, T3Palette.border(dark), RoundedCornerShape(14.dp))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Usage limits",
                color = T3Palette.ink(dark),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = "Refresh usage",
                tint = T3Palette.subtle(dark),
                modifier = Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onRefresh
                    )
                    .padding(5.dp)
            )
        }
        HorizontalDivider(color = T3Palette.divider(dark), thickness = 1.dp)
        Column(modifier = Modifier.padding(14.dp)) {
            if (loading) {
                ShimmerBlock(dark, RoundedCornerShape(6.dp), Modifier.fillMaxWidth().height(12.dp))
                Spacer(Modifier.height(10.dp))
                ShimmerBlock(dark, RoundedCornerShape(6.dp), Modifier.fillMaxWidth(0.6f).height(12.dp))
            } else {
                usage.windows.forEachIndexed { index, window ->
                    if (index > 0) Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = window.label,
                            color = T3Palette.ink(dark),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "${window.usedPercent.toInt()}% used",
                            color = T3Palette.muted(dark),
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(T3Palette.chipBg(dark))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth((window.usedPercent / 100.0).coerceIn(0.0, 1.0).toFloat())
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(3.dp))
                                .background(usageTone(window.usedPercent, dark))
                        )
                    }
                    val left = resetsIn(window.resetsAt)
                    if (left != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "$left · resets ${resetsAtText(window.resetsAt)}",
                            color = T3Palette.subtle(dark),
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ModernSubscriptionsContent(
    providers: List<SubscriptionProviderData>,
    selectedId: String,
    selectedModel: String,
    activeProvider: String,
    activeModel: String,
    autoRoute: Boolean,
    query: String,
    loading: Boolean,
    error: String,
    dark: Boolean,
    lastCheckedMs: Long,
    usage: ProviderUsageData?,
    usageLoading: Boolean,
    customModelDraft: String,
    customModels: List<String>,
    favoriteModels: Set<String>,
    openrouterKey: String,
    onSelectProvider: (String) -> Unit,
    onQuery: (String) -> Unit,
    onSelectModel: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onCustomModelDraft: (String) -> Unit,
    onAddCustomModel: (String) -> Unit,
    onRemoveCustomModel: (String) -> Unit,
    onToggleAutoRoute: (Boolean) -> Unit,
    onOpenRouterKey: (String) -> Unit,
    onSaveOpenRouterKey: () -> Unit,
    onInstall: (String) -> Unit,
    onSignIn: (String) -> Unit,
    onUse: (String, String) -> Unit,
    onOpenByok: () -> Unit,
    onRetry: () -> Unit,
    onRefresh: () -> Unit,
    onRefreshUsage: () -> Unit,
    onOpenDocs: (String) -> Unit
) {
    val selected = providers.firstOrNull { it.id == selectedId }
    var addingCustom by remember(selectedId) { mutableStateOf(false) }

    val readyCount = remember(providers) {
        providers.count { it.supported && it.installed && (it.authenticated || !it.signInRequired) }
    }
    val activeLabel = remember(providers, activeProvider) {
        if (activeProvider == "byok" || activeProvider.isEmpty()) "Your own key"
        else providers.firstOrNull { it.id == activeProvider }?.name ?: activeProvider
    }

    // Merge server/fallback models with owner's saved custom slugs for this provider (T3 deriveProviderModelsForDisplay).
    val combinedModels = remember(selected, customModels) {
        val base = selected?.models.orEmpty()
        val baseIds = base.map { it.id }.toSet()
        val extras = customModels
            .filter { it.isNotBlank() && it !in baseIds }
            .map { slug -> SubscriptionModelData(id = slug, name = slug, description = "Custom model slug", vision = true, isCustom = true) }
        base + extras
    }

    // Filter + group favorites to the top (T3 groupModelsForDisplay).
    val groupedModels = remember(combinedModels, query, favoriteModels) {
        val needle = query.trim()
        val matching = if (needle.isEmpty()) combinedModels else combinedModels.filter {
            it.name.contains(needle, ignoreCase = true) || it.id.contains(needle, ignoreCase = true)
        }
        val favs = matching.filter { it.id in favoriteModels }
        val rest = matching.filter { it.id !in favoriteModels }
        Pair(favs, rest)
    }

    val (favModels, otherModels) = groupedModels
    val nowMs = System.currentTimeMillis()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. T3 Providers Overview Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Providers",
                        color = T3Palette.ink(dark),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "$readyCount ready · Active: $activeLabel",
                        color = T3Palette.muted(dark),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .background(T3Palette.card(dark))
                            .border(1.dp, T3Palette.border(dark), RoundedCornerShape(9.dp))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onOpenByok
                            )
                            .padding(horizontal = 9.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Key,
                            contentDescription = "Bring your own key",
                            tint = if (activeProvider == "byok") PockoColors.EmeraldReady else T3Palette.muted(dark),
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = "BYOK",
                            color = if (activeProvider == "byok") PockoColors.EmeraldReady else T3Palette.ink(dark),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .background(T3Palette.card(dark))
                            .border(1.dp, T3Palette.border(dark), RoundedCornerShape(9.dp))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onRefresh
                            )
                            .padding(horizontal = 9.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh provider status",
                            tint = T3Palette.muted(dark),
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = if (loading) "Refreshing…" else formatCheckedAt(lastCheckedMs, nowMs),
                            color = T3Palette.muted(dark),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }

        if (loading && providers.isEmpty()) {
            item { SubscriptionsSkeleton(dark) }
            return@LazyColumn
        }

        if (error.isNotEmpty() && providers.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(T3Palette.card(dark))
                        .border(1.dp, T3Palette.border(dark), RoundedCornerShape(14.dp))
                        .padding(16.dp)
                ) {
                    Text(text = error, color = T3Palette.muted(dark), fontSize = 13.sp)
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = onRetry,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = PockoColors.PrimaryBlue),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        modifier = Modifier.height(36.dp)
                    ) {
                        Icon(Icons.Rounded.Refresh, null, tint = Color.White, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Try again", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            return@LazyColumn
        }

        // 2. T3 Compact Provider Instance Strip
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(providers, key = { it.id }) { provider ->
                    val isSelected = provider.id == selectedId
                    val isActive = provider.id == activeProvider
                    val dotColor = statusColor(provider, dark)
                    Column(
                        modifier = Modifier
                            .widthIn(min = 128.dp, max = 168.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (isSelected) T3Palette.cardSelected(dark) else T3Palette.card(dark))
                            .border(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) PockoColors.PrimaryBlue.copy(alpha = 0.7f) else T3Palette.border(dark),
                                shape = RoundedCornerShape(12.dp)
                            )
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { onSelectProvider(provider.id) }
                            )
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ProviderMark(provider, 18, dark)
                            Spacer(Modifier.width(7.dp))
                            Text(
                                text = provider.name,
                                color = T3Palette.ink(dark),
                                fontSize = 13.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (isActive) {
                                Spacer(Modifier.width(6.dp))
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(PockoColors.EmeraldReady)
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(dotColor)
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = if (isActive) "Active" else shortStatus(provider),
                                color = if (isActive) PockoColors.EmeraldReady else T3Palette.muted(dark),
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        if (selected == null) return@LazyColumn

        val isProviderActive = activeProvider == selected.id
        val usable = selected.installed && (selected.authenticated || !selected.signInRequired)

        // 3. T3 Provider Instance Editor Card (divided SettingsGroup)
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(T3Palette.card(dark))
                    .border(1.dp, T3Palette.border(dark), RoundedCornerShape(14.dp))
            ) {
                // Header Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ProviderMark(selected, 22, dark)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = selected.name,
                        color = T3Palette.ink(dark),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val ver = shortVersion(selected.version)
                    if (ver.isNotEmpty()) {
                        Spacer(Modifier.width(8.dp))
                        T3Badge(
                            label = ver,
                            textColor = T3Palette.muted(dark),
                            backgroundColor = T3Palette.chipBg(dark),
                            monospace = true
                        )
                    }
                    if (isProviderActive) {
                        Spacer(Modifier.width(6.dp))
                        T3Badge(
                            label = "Active",
                            textColor = PockoColors.EmeraldReady,
                            backgroundColor = PockoColors.EmeraldReady.copy(alpha = 0.14f)
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Check ${selected.name} again",
                        tint = T3Palette.subtle(dark),
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onRefresh
                            )
                            .padding(5.dp)
                    )
                    if (selected.docs.isNotEmpty()) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = "Open ${selected.name} docs",
                            tint = T3Palette.subtle(dark),
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { onOpenDocs(selected.id) }
                                )
                                .padding(5.dp)
                        )
                    }
                }

                HorizontalDivider(color = T3Palette.divider(dark), thickness = 1.dp)

                // Status & Action Row
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Status",
                                color = T3Palette.subtle(dark),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(Modifier.height(3.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(statusColor(selected, dark))
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = statusLine(selected),
                                    color = T3Palette.ink(dark),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }

                        if (selected.supported) {
                            Spacer(Modifier.width(8.dp))
                            if (usable && isProviderActive && (selectedModel.isEmpty() || selectedModel == activeModel)) {
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(PockoColors.EmeraldReady.copy(alpha = 0.14f))
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = PockoColors.EmeraldReady,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "Active",
                                        color = PockoColors.EmeraldReady,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            } else {
                                Button(
                                    onClick = {
                                        when {
                                            selected.installing -> Unit
                                            !selected.installed -> onInstall(selected.id)
                                            !selected.signInKnown && selected.signInRequired -> Unit
                                            !selected.authenticated && selected.signInRequired -> onSignIn(selected.id)
                                            else -> onUse(selected.id, selectedModel)
                                        }
                                    },
                                    enabled = !selected.installing && (selected.signInKnown || !selected.signInRequired),
                                    shape = RoundedCornerShape(9.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (usable) PockoColors.PrimaryBlue.copy(alpha = 0.16f) else PockoColors.PrimaryBlue,
                                        disabledContainerColor = T3Palette.chipBg(dark)
                                    ),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                                    modifier = Modifier.height(36.dp)
                                ) {
                                    if (!selected.installed && !selected.installing) {
                                        Icon(Icons.Rounded.Download, null, tint = Color.White, modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(5.dp))
                                    } else if (selected.installed && !selected.authenticated && selected.signInRequired && selected.signInKnown) {
                                        Icon(Icons.Rounded.Terminal, null, tint = Color.White, modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(5.dp))
                                    }
                                    Text(
                                        text = when {
                                            selected.installing -> "Installing…"
                                            !selected.installed -> "Install CLI"
                                            !selected.signInKnown && selected.signInRequired -> "Checking…"
                                            !selected.authenticated && selected.signInRequired -> "Sign in"
                                            isProviderActive -> "Apply model"
                                            else -> "Use provider"
                                        },
                                        color = if (usable) PockoColors.PrimaryBlue else Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }

                    if (!selected.supported && selected.reason.isNotEmpty()) {
                        Text(
                            text = selected.reason,
                            color = T3Palette.muted(dark),
                            fontSize = 12.sp
                        )
                    }

                    if (selected.installed && !selected.authenticated && !selected.signInRequired) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { onSignIn(selected.id) }
                                )
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Terminal,
                                contentDescription = null,
                                tint = PockoColors.PrimaryBlue,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "Sign in to unlock your plan's extra models",
                                color = PockoColors.PrimaryBlue,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    if (selected.installOutput.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(9.dp))
                                .background(T3Palette.terminal(dark))
                                .border(
                                    1.dp,
                                    if (selected.installFailed) PockoColors.RoseAttention.copy(alpha = 0.5f) else T3Palette.border(dark),
                                    RoundedCornerShape(9.dp)
                                )
                                .padding(10.dp)
                        ) {
                            Text(
                                text = selected.installOutput,
                                color = if (selected.installFailed) PockoColors.RoseAttention else T3Palette.muted(dark),
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 6,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Auto-Route Setting Row
                if (selected.supported && selected.installed) {
                    HorizontalDivider(color = T3Palette.divider(dark), thickness = 1.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Auto-route models",
                                color = T3Palette.ink(dark),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Fast models for routines, flagship for coding, vision for images",
                                color = T3Palette.muted(dark),
                                fontSize = 11.5.sp
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Switch(
                            checked = autoRoute,
                            onCheckedChange = onToggleAutoRoute,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = PockoColors.PrimaryBlue
                            )
                        )
                    }
                }

                // OpenRouter Environment Row (OpenCode)
                if (selected.id == "opencode" && selected.installed) {
                    HorizontalDivider(color = T3Palette.divider(dark), thickness = 1.dp)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "OPENROUTER_API_KEY",
                                color = T3Palette.ink(dark),
                                fontSize = 11.5.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (selected.openrouterConfigured) {
                                T3Badge(
                                    label = "Connected",
                                    textColor = PockoColors.EmeraldReady,
                                    backgroundColor = PockoColors.EmeraldReady.copy(alpha = 0.14f)
                                )
                            }
                        }
                        T3SecretField(
                            value = openrouterKey,
                            placeholder = "sk-or-v1-…",
                            action = if (selected.openrouterConfigured) "Replace" else "Save",
                            dark = dark,
                            onChange = onOpenRouterKey,
                            onSave = onSaveOpenRouterKey
                        )
                        Text(
                            text = if (selected.openrouterConfigured)
                                "OpenRouter Auto and Auto Code are active in the model list below."
                            else
                                "Optional key from openrouter.ai/settings/keys. Stored only in OpenCode's own auth file on this phone.",
                            color = T3Palette.subtle(dark),
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }

        // 4. T3 Usage Limits Section
        if (selected.supported && selected.installed && usage != null && usage.reported && usage.windows.isNotEmpty()) {
            item {
                UsageSection(usage, usageLoading, dark, onRefreshUsage)
            }
        }

        // 5. T3 Models Section Card (always visible for supported providers so latest models are inspectable)
        if (selected.supported) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(T3Palette.card(dark))
                        .border(1.dp, T3Palette.border(dark), RoundedCornerShape(14.dp))
                ) {
                    // Models Header
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Models",
                                color = T3Palette.ink(dark),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            val sourceLabel = if (selected.modelSource == "cli") "From CLI" else "Built-in fallback"
                            val favSuffix = if (favModels.isNotEmpty()) " · ${favModels.size} starred" else ""
                            Text(
                                text = "${combinedModels.size} models$favSuffix · $sourceLabel",
                                color = T3Palette.subtle(dark),
                                fontSize = 11.sp
                            )
                        }
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (addingCustom) PockoColors.PrimaryBlue.copy(alpha = 0.14f) else T3Palette.chipBg(dark))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { addingCustom = !addingCustom }
                                )
                                .padding(horizontal = 9.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = "Add custom model",
                                tint = if (addingCustom) PockoColors.PrimaryBlue else T3Palette.ink(dark),
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "Add custom",
                                color = if (addingCustom) PockoColors.PrimaryBlue else T3Palette.ink(dark),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    HorizontalDivider(color = T3Palette.divider(dark), thickness = 1.dp)

                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AnimatedVisibility(visible = addingCustom) {
                            T3CustomModelDrawer(
                                providerId = selected.id,
                                value = customModelDraft,
                                dark = dark,
                                onChange = onCustomModelDraft,
                                onAdd = { slug ->
                                    onAddCustomModel(slug)
                                    addingCustom = false
                                },
                                onCancel = {
                                    onCustomModelDraft("")
                                    addingCustom = false
                                }
                            )
                        }

                        if (combinedModels.size > 5 || query.isNotEmpty()) {
                            T3FilterField(
                                value = query,
                                placeholder = "Filter models…",
                                dark = dark,
                                onChange = onQuery
                            )
                        }

                        if (favModels.isEmpty() && otherModels.isEmpty()) {
                            Text(
                                text = if (query.isEmpty()) "No models reported for this provider yet." else "No models match \"$query\".",
                                color = T3Palette.muted(dark),
                                fontSize = 12.5.sp,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)
                            )
                        } else {
                            if (favModels.isNotEmpty()) {
                                Text(
                                    text = "FAVORITES",
                                    color = T3Palette.subtle(dark),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.05.em,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                                favModels.forEach { model ->
                                    T3ModelRow(
                                        model = model,
                                        selected = model.id == selectedModel,
                                        isActive = isProviderActive && model.id == activeModel,
                                        isFavorite = true,
                                        dark = dark,
                                        onSelect = { onSelectModel(model.id) },
                                        onToggleFavorite = { onToggleFavorite(model.id) },
                                        onRemoveCustom = if (model.isCustom) ({ onRemoveCustomModel(model.id) }) else null
                                    )
                                }
                            }
                            if (otherModels.isNotEmpty()) {
                                if (favModels.isNotEmpty()) {
                                    Text(
                                        text = "ALL MODELS",
                                        color = T3Palette.subtle(dark),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.05.em,
                                        modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 2.dp)
                                    )
                                }
                                otherModels.forEach { model ->
                                    T3ModelRow(
                                        model = model,
                                        selected = model.id == selectedModel,
                                        isActive = isProviderActive && model.id == activeModel,
                                        isFavorite = false,
                                        dark = dark,
                                        onSelect = { onSelectModel(model.id) },
                                        onToggleFavorite = { onToggleFavorite(model.id) },
                                        onRemoveCustom = if (model.isCustom) ({ onRemoveCustomModel(model.id) }) else null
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

object ModernSubscriptions {
    @JvmStatic
    fun create(
        context: Context,
        controller: SubscriptionsController
    ): View = ComposeView(context).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            PockoTheme(darkTheme = AgentStyle.dark) {
                val providers = controller.providers.value
                val selectedId = controller.selectedId.value
                val selectedModel = controller.selectedModel.value
                val activeProvider = controller.activeProvider.value
                val activeModel = controller.activeModel.value
                val autoRoute = controller.autoRoute.value
                val query = controller.query.value
                val loading = controller.loading.value
                val error = controller.error.value
                val lastCheckedMs = controller.lastCheckedMs.value
                val usage = controller.usage.value
                val usageLoading = controller.usageLoading.value
                val customModelDraft = controller.customModelDraft.value
                val customModels = controller.customModelsFor(selectedId)
                val favoriteModels = controller.favoritesFor(selectedId)
                val openrouterKey = controller.openrouterKey.value
                ModernSubscriptionsContent(
                    providers = providers,
                    selectedId = selectedId,
                    selectedModel = selectedModel,
                    activeProvider = activeProvider,
                    activeModel = activeModel,
                    autoRoute = autoRoute,
                    query = query,
                    loading = loading,
                    error = error,
                    dark = AgentStyle.dark,
                    lastCheckedMs = lastCheckedMs,
                    usage = usage,
                    usageLoading = usageLoading,
                    customModelDraft = customModelDraft,
                    customModels = customModels,
                    favoriteModels = favoriteModels,
                    openrouterKey = openrouterKey,
                    onSelectProvider = { controller.select(it) },
                    onQuery = { controller.query.value = it },
                    onSelectModel = { controller.chooseModel(it) },
                    onToggleFavorite = { controller.toggleFavorite(selectedId, it) },
                    onCustomModelDraft = { controller.customModelDraft.value = it },
                    onAddCustomModel = { controller.addCustomModel(selectedId, it) },
                    onRemoveCustomModel = { controller.removeCustomModel(selectedId, it) },
                    onToggleAutoRoute = { controller.setAutoRoute(it) },
                    onOpenRouterKey = { controller.openrouterKey.value = it },
                    onSaveOpenRouterKey = { controller.saveOpenRouterKey() },
                    onInstall = { controller.install(it) },
                    onSignIn = { controller.signIn(it) },
                    onUse = { id, model -> controller.use(id, model) },
                    onOpenByok = { controller.openByok() },
                    onRetry = { controller.load(true) },
                    onRefresh = { controller.load(true) },
                    onRefreshUsage = { controller.loadUsage(controller.selectedId.value, true) },
                    onOpenDocs = { controller.openDocs(it) }
                )
            }
        }
    }
}

/** Reads the provider list the backend reports and keeps the T3-style screen in step with it. */
class SubscriptionsController(
    private val app: BotsActivity,
    private val onSignInTerminal: java.util.function.Consumer<JSONObject>
) {
    val providers = mutableStateOf(emptyList<SubscriptionProviderData>())
    val selectedId = mutableStateOf("")
    val selectedModel = mutableStateOf("")
    val query = mutableStateOf("")
    val loading = mutableStateOf(true)
    val error = mutableStateOf("")
    val lastCheckedMs = mutableStateOf(0L)
    /** The provider every bot runs on, and the model it runs on. */
    val activeProvider = mutableStateOf("")
    val activeModel = mutableStateOf("")
    val autoRoute = mutableStateOf(false)
    /** How much of the plan is left, as the provider's own CLI reported it. */
    val usage = mutableStateOf<ProviderUsageData?>(null)
    val usageLoading = mutableStateOf(false)
    /** Draft text inside the inline Add custom model drawer. */
    val customModelDraft = mutableStateOf("")
    /** Per-provider starred models and custom model slugs persisted locally. */
    private val favoritesByProvider = mutableStateOf<Map<String, Set<String>>>(emptyMap())
    private val customModelsByProvider = mutableStateOf<Map<String, List<String>>>(emptyMap())
    /** The OpenRouter key while the owner is typing it. It is saved by the OpenCode CLI, not here. */
    val openrouterKey = mutableStateOf("")

    private val prefs by lazy { app.getSharedPreferences("pocko-sub-prefs", Context.MODE_PRIVATE) }
    private var epoch = 0
    private var installEpoch = 0
    private var signInReads = 0
    private val signInReadDelayMs = 4000L
    private val signInReadLimit = 15
    private var signInWatch = 0

    private fun SubscriptionProviderData.awaitingSignInRead() = installed && signInRequired && !signInKnown

    fun favoritesFor(providerId: String): Set<String> {
        if (providerId.isEmpty()) return emptySet()
        favoritesByProvider.value[providerId]?.let { return it }
        val loaded = prefs.getStringSet("fav-$providerId", emptySet())?.toSet() ?: emptySet()
        favoritesByProvider.value = favoritesByProvider.value + (providerId to loaded)
        return loaded
    }

    fun customModelsFor(providerId: String): List<String> {
        if (providerId.isEmpty()) return emptyList()
        customModelsByProvider.value[providerId]?.let { return it }
        val raw = prefs.getString("custom-$providerId", "") ?: ""
        val loaded = raw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        customModelsByProvider.value = customModelsByProvider.value + (providerId to loaded)
        return loaded
    }

    fun toggleFavorite(providerId: String, modelId: String) {
        if (providerId.isEmpty() || modelId.isEmpty()) return
        val current = favoritesFor(providerId)
        val next = if (modelId in current) current - modelId else current + modelId
        favoritesByProvider.value = favoritesByProvider.value + (providerId to next)
        prefs.edit().putStringSet("fav-$providerId", next).apply()
    }

    fun addCustomModel(providerId: String, slug: String) {
        val clean = slug.trim()
        if (providerId.isEmpty() || clean.isEmpty()) return
        val current = customModelsFor(providerId)
        val next = (current + clean).distinct()
        customModelsByProvider.value = customModelsByProvider.value + (providerId to next)
        prefs.edit().putString("custom-$providerId", next.joinToString("\n")).apply()
        customModelDraft.value = ""
        chooseModel(clean)
    }

    fun removeCustomModel(providerId: String, slug: String) {
        if (providerId.isEmpty() || slug.isEmpty()) return
        val next = customModelsFor(providerId).filterNot { it == slug }
        customModelsByProvider.value = customModelsByProvider.value + (providerId to next)
        prefs.edit().putString("custom-$providerId", next.joinToString("\n")).apply()
        val favs = favoritesFor(providerId)
        if (slug in favs) {
            val nextFavs = favs - slug
            favoritesByProvider.value = favoritesByProvider.value + (providerId to nextFavs)
            prefs.edit().putStringSet("fav-$providerId", nextFavs).apply()
        }
    }

    fun chooseModel(modelId: String) {
        selectedModel.value = modelId
        val id = selectedId.value
        val provider = providers.value.firstOrNull { it.id == id }
        val usable = provider != null && provider.installed && (provider.authenticated || !provider.signInRequired)
        // Instant T3-style apply when already running on this provider.
        if (id.isNotEmpty() && id == activeProvider.value && usable) {
            use(id, modelId)
        }
    }

    fun setAutoRoute(enabled: Boolean) {
        autoRoute.value = enabled
        app.marketplaceRequest(
            "PUT",
            "/settings",
            app.json("autoRoute", enabled),
            { value ->
                (value as? JSONObject)?.let { app.currentState().put("settings", it) }
            },
            { autoRoute.value = !enabled }
        )
    }

    fun openByok() {
        app.showSettingsPage("BYOK")
    }

    /**
     * Reads the provider list.
     *
     * A plain read may come from the backend's minute-old cache. A read the owner asked for asks
     * every CLI again, so Retry and Refresh show what is true now, not what was true a minute ago.
     */
    fun load(refresh: Boolean = false) {
        val current = ++epoch
        signInReads = 0
        loading.value = true
        error.value = ""
        app.marketplaceRequest("GET", "/providers" + if (refresh) "?refresh=1" else "", null, { value ->
            if (current != epoch) return@marketplaceRequest
            loading.value = false
            lastCheckedMs.value = System.currentTimeMillis()
            val list = (value as? JSONArray) ?: JSONArray()
            val fresh = (0 until list.length()).mapNotNull { index ->
                (list.optJSONObject(index) ?: return@mapNotNull null).let(::parseProvider)
            }
            providers.value = fresh.map { next ->
                val cur = providers.value.firstOrNull { it.id == next.id }
                if (cur == null || !cur.installing) next
                else next.copy(installing = true, installOutput = cur.installOutput, installFailed = cur.installFailed)
            }
            val settings = app.currentState().optJSONObject("settings")
            activeProvider.value = settings?.optString("executionProvider", "byok") ?: "byok"
            activeModel.value = settings?.optString("providerModel", "") ?: ""
            autoRoute.value = settings?.optBoolean("autoRoute", false) ?: false
            if (selectedId.value.isEmpty()) {
                selectedId.value = providers.value.firstOrNull { it.id == activeProvider.value }?.id
                    ?: providers.value.firstOrNull { it.supported }?.id
                    ?: providers.value.firstOrNull()?.id
                    ?: ""
            }
            val models = providers.value.firstOrNull { it.id == selectedId.value }?.models.orEmpty()
            val customs = customModelsFor(selectedId.value)
            val chosen = selectedModel.value.ifEmpty {
                if (activeProvider.value == selectedId.value) activeModel.value else ""
            }
            selectedModel.value = if (models.any { it.id == chosen } || customs.contains(chosen)) chosen else ""
            if (selectedId.value.isNotEmpty()) loadUsage(selectedId.value)
            if (providers.value.any { it.awaitingSignInRead() }) scheduleSignInRead() else signInReads = 0
        }, { message ->
            if (current != epoch) return@marketplaceRequest
            loading.value = false
            error.value = message ?: "Couldn't load your subscriptions."
        })
    }

    fun loadUsage(id: String, refresh: Boolean = false) {
        if (id.isEmpty()) return
        usageLoading.value = true
        app.marketplaceRequest("GET", "/providers/$id/usage" + if (refresh) "?refresh=1" else "", null, { value ->
            usageLoading.value = false
            val json = value as? JSONObject ?: return@marketplaceRequest
            val windows = json.optJSONArray("windows")
            usage.value = ProviderUsageData(
                providerId = json.optString("providerId", id),
                providerName = json.optString("providerName"),
                reported = json.optBoolean("reported"),
                windows = (0 until (windows?.length() ?: 0)).mapNotNull { index ->
                    val window = windows?.optJSONObject(index) ?: return@mapNotNull null
                    UsageWindowData(
                        label = window.optString("label"),
                        usedPercent = window.optDouble("usedPercent", 0.0),
                        windowDurationMins = if (window.has("windowDurationMins") && !window.isNull("windowDurationMins"))
                            window.optInt("windowDurationMins") else null,
                        resetsAt = if (window.has("resetsAt") && !window.isNull("resetsAt"))
                            window.optLong("resetsAt") else null
                    )
                },
                note = json.optString("note")
            )
        }, { message ->
            usageLoading.value = false
            usage.value = ProviderUsageData(id, "", false, emptyList(), message ?: "Couldn't read the usage limits.")
        })
    }

    private fun refreshProviders() {
        app.marketplaceRequest("GET", "/providers?refresh=1", null, { value ->
            val list = (value as? JSONArray) ?: return@marketplaceRequest
            lastCheckedMs.value = System.currentTimeMillis()
            val fresh = (0 until list.length()).mapNotNull { index ->
                (list.optJSONObject(index) ?: return@mapNotNull null).let(::parseProvider)
            }
            providers.value = providers.value.map { current ->
                val next = fresh.firstOrNull { it.id == current.id } ?: return@map current
                current.copy(
                    installed = next.installed,
                    authenticated = next.authenticated,
                    signInKnown = next.signInKnown,
                    version = next.version,
                    models = if (next.models.isEmpty()) current.models else next.models,
                    modelSource = next.modelSource
                )
            }
            if (providers.value.any { it.awaitingSignInRead() }) scheduleSignInRead() else signInReads = 0
        }, { })
    }

    private fun scheduleSignInRead() {
        if (providers.value.none { it.awaitingSignInRead() }) { signInReads = 0; return }
        if (signInReads >= signInReadLimit) return
        signInReads++
        app.mainHandler().postDelayed({
            if (providers.value.any { it.awaitingSignInRead() }) refreshProviders()
        }, signInReadDelayMs)
    }

    fun select(id: String) {
        selectedId.value = id
        query.value = ""
        customModelDraft.value = ""
        loadUsage(id)
        val current = ++epoch
        app.marketplaceRequest("GET", "/providers/$id/models", null, { value ->
            if (current != epoch) return@marketplaceRequest
            val models = (value as? JSONObject)?.optJSONArray("models")
            val parsed = (0 until (models?.length() ?: 0)).mapNotNull { index ->
                val model = models?.optJSONObject(index) ?: return@mapNotNull null
                SubscriptionModelData(
                    id = model.optString("id"),
                    name = model.optString("name").ifEmpty { model.optString("id") },
                    description = model.optString("description"),
                    vision = model.optBoolean("vision", false)
                )
            }.filter { it.id.isNotEmpty() }
            providers.value = providers.value.map { provider ->
                if (provider.id != id) provider
                else provider.copy(models = parsed, modelSource = (value as? JSONObject)?.optString("source") ?: "fallback")
            }
            val customs = customModelsFor(id)
            val chosen = if (activeProvider.value == id) activeModel.value else ""
            selectedModel.value = if (parsed.any { it.id == chosen } || customs.contains(chosen)) chosen else ""
        }, { })
    }

    fun install(id: String) {
        val current = ++installEpoch
        update(id) { it.copy(installing = true, installOutput = "", installFailed = false) }
        app.marketplaceRequest("POST", "/providers/$id/install", app.json(), { value ->
            if (current != installEpoch) return@marketplaceRequest
            val job = value as? JSONObject ?: return@marketplaceRequest
            pollInstall(id, job.optString("id"), current)
        }, { message ->
            if (current != installEpoch) return@marketplaceRequest
            update(id) { it.copy(installing = false, installFailed = true, installOutput = message ?: "Installation failed.") }
        })
    }

    private fun pollInstall(id: String, jobId: String, current: Int) {
        if (jobId.isEmpty()) return
        app.marketplaceRequest("GET", "/providers/$id/install/$jobId", null, { value ->
            if (current != installEpoch) return@marketplaceRequest
            val job = value as? JSONObject ?: return@marketplaceRequest
            val output = job.optString("output")
            if (job.optString("status") == "running") {
                update(id) { it.copy(installing = true, installOutput = output.takeLast(400)) }
                app.mainHandler().postDelayed({ pollInstall(id, jobId, current) }, 1200)
                return@marketplaceRequest
            }
            val ok = job.optInt("exitCode", -1) == 0
            update(id) {
                it.copy(
                    installing = false,
                    installFailed = !ok,
                    installOutput = if (ok) "Installation complete. Sign in to finish." else output.takeLast(400)
                )
            }
            if (ok) load()
        }, { message ->
            if (current != installEpoch) return@marketplaceRequest
            update(id) { it.copy(installing = true, installOutput = message ?: "Reconnecting to installation…") }
            app.mainHandler().postDelayed({ pollInstall(id, jobId, current) }, 2000)
        })
    }

    fun saveOpenRouterKey() {
        val key = openrouterKey.value.trim()
        if (key.isEmpty()) return
        app.marketplaceRequest("PUT", "/providers/opencode/openrouter", app.json("key", key), { value ->
            openrouterKey.value = ""
            val configured = (value as? JSONObject)?.optBoolean("configured", true) ?: true
            update("opencode") {
                it.copy(
                    openrouterConfigured = configured,
                    installFailed = false,
                    installOutput = if (configured) "OpenRouter is connected. Auto and Auto Code are in the list." else "The key was not kept."
                )
            }
            load()
        }, { message ->
            update("opencode") { it.copy(installFailed = true, installOutput = message ?: "OpenRouter key was not saved.") }
        })
    }

    fun signIn(id: String) {
        app.marketplaceRequest("POST", "/providers/$id/login", app.json(), { value ->
            val terminal = value as? JSONObject ?: return@marketplaceRequest
            update(id) { it.copy(signInKnown = false) }
            onSignInTerminal.accept(terminal)
            watchSignIn(id)
        }, { message ->
            update(id) { it.copy(installOutput = message ?: "Sign-in could not start.") }
        })
    }

    private fun watchSignIn(id: String) {
        if (++signInWatch > 100) return
        app.mainHandler().postDelayed({
            app.marketplaceRequest("GET", "/providers?refresh=1", null, { value ->
                val list = value as? JSONArray ?: return@marketplaceRequest
                lastCheckedMs.value = System.currentTimeMillis()
                val fresh = (0 until list.length()).mapNotNull { index ->
                    (list.optJSONObject(index) ?: return@mapNotNull null).let(::parseProvider)
                }
                providers.value = providers.value.map { current ->
                    fresh.firstOrNull { it.id == current.id } ?: current
                }
                val provider = providers.value.firstOrNull { it.id == id }
                if (provider != null && provider.authenticated) {
                    signInWatch = 0
                    loading.value = false
                    if (selectedId.value == id) loadUsage(id, true)
                } else watchSignIn(id)
            }, { watchSignIn(id) })
        }, if (signInWatch < 3) 2000L else 4000L)
    }

    fun use(id: String, model: String) {
        val current = ++epoch
        val chosen = model.ifEmpty { "default" }
        app.marketplaceRequest(
            "PUT",
            "/settings",
            app.json("executionProvider", id, "providerModel", chosen),
            { value ->
                if (current != epoch) return@marketplaceRequest
                (value as? JSONObject)?.let { app.currentState().put("settings", it) }
                activeProvider.value = id
                activeModel.value = chosen
                selectedModel.value = chosen
            },
            { message -> update(id) { it.copy(installOutput = message ?: "Couldn't save that choice.") } }
        )
    }

    fun openDocs(id: String) {
        val docs = providers.value.firstOrNull { it.id == id }?.docs ?: return
        if (docs.isNotEmpty()) app.openUrl(docs)
    }

    private fun update(id: String, change: (SubscriptionProviderData) -> SubscriptionProviderData) {
        providers.value = providers.value.map { if (it.id == id) change(it) else it }
    }

    private fun parseProvider(json: JSONObject): SubscriptionProviderData {
        val models = json.optJSONArray("models")
        val installation = json.optJSONObject("installation")
        val installStatus = installation?.optString("status") ?: ""
        val isInstalling = installation != null && installStatus == "running"
        val didFail = installation != null && installStatus != "running" && installation.has("exitCode") && !installation.isNull("exitCode") && installation.optInt("exitCode", 0) != 0
        return SubscriptionProviderData(
            id = json.optString("id"),
            name = json.optString("name"),
            supported = json.optBoolean("supported"),
            reason = json.optString("reason"),
            installed = json.optBoolean("installed"),
            authenticated = json.optBoolean("authenticated"),
            signInRequired = json.optBoolean("signInRequired", true),
            signInKnown = json.optBoolean("signInKnown", true),
            version = json.optString("version"),
            docs = json.optString("docs"),
            models = (0 until (models?.length() ?: 0)).mapNotNull { index ->
                val model = models?.optJSONObject(index) ?: return@mapNotNull null
                SubscriptionModelData(
                    id = model.optString("id"),
                    name = model.optString("name").ifEmpty { model.optString("id") },
                    description = model.optString("description"),
                    vision = model.optBoolean("vision", false)
                )
            }.filter { it.id.isNotEmpty() },
            modelSource = json.optString("modelSource"),
            openrouterConfigured = json.optBoolean("openrouterConfigured"),
            installing = isInstalling,
            installFailed = didFail,
            installOutput = if (isInstalling || didFail) installation?.optString("output")?.takeLast(400) ?: "" else ""
        )
    }
}

@Preview(name = "T3 Subscriptions - Dark", showBackground = true, backgroundColor = 0xFF09090B)
@Composable
private fun PreviewSubscriptionsDark() {
    PockoTheme(darkTheme = true) {
        ModernSubscriptionsContent(
            providers = listOf(
                SubscriptionProviderData(
                    id = "codex", name = "Codex", supported = true, reason = "", installed = true, authenticated = true,
                    version = "0.177.3", docs = "https://developers.openai.com/codex", modelSource = "cli",
                    models = listOf(
                        SubscriptionModelData("gpt-6.3-astra", "GPT-6.3 Astra", "Latest flagship model for hard coding and reasoning.", vision = true),
                        SubscriptionModelData("gpt-6.2-sol", "GPT-6.2 Sol", "Strong reasoning model for complex work.", vision = true),
                        SubscriptionModelData("gpt-6-luna", "GPT-6 Luna", "Fast and efficient for everyday agent work.", vision = true)
                    )
                ),
                SubscriptionProviderData(
                    id = "claude", name = "Claude", supported = true, reason = "", installed = true, authenticated = true,
                    version = "2.1.321", docs = "https://code.claude.com", modelSource = "fallback",
                    models = listOf(
                        SubscriptionModelData("claude-opus-5-5", "Claude Opus 5.5", "The strongest model for hard problems.", vision = true),
                        SubscriptionModelData("claude-sonnet-5-5", "Claude Sonnet 5.5", "Balanced model for most work.", vision = true),
                        SubscriptionModelData("claude-haiku-5-5", "Claude Haiku 5.5", "Fastest model for quick edits.", vision = true)
                    )
                ),
                SubscriptionProviderData(
                    id = "opencode", name = "OpenCode", supported = true, reason = "", installed = true, authenticated = false,
                    signInRequired = false, version = "2.0.18", docs = "https://opencode.ai/docs/cli/", modelSource = "fallback",
                    models = listOf(
                        SubscriptionModelData("opencode/big-pickle", "Big Pickle", "Free OpenCode model."),
                        SubscriptionModelData("opencode/nemotron-3.5-super-vl-free", "Nemotron 3.5 Super VL Free", "Free OpenCode vision model.", vision = true)
                    )
                )
            ),
            selectedId = "codex",
            activeProvider = "codex",
            activeModel = "gpt-6.3-astra",
            selectedModel = "gpt-6.3-astra",
            autoRoute = true,
            query = "",
            loading = false,
            error = "",
            dark = true,
            lastCheckedMs = System.currentTimeMillis() - 5000,
            usage = ProviderUsageData(
                providerId = "codex",
                providerName = "Codex",
                reported = true,
                windows = listOf(
                    UsageWindowData("5-hour limit", 42.0, 300, System.currentTimeMillis() / 1000 + 3600),
                    UsageWindowData("Weekly limit", 18.0, 10080, System.currentTimeMillis() / 1000 + 86400 * 3)
                ),
                note = ""
            ),
            usageLoading = false,
            customModelDraft = "",
            customModels = emptyList(),
            favoriteModels = setOf("gpt-6.3-astra"),
            openrouterKey = "",
            onSelectProvider = {},
            onQuery = {},
            onSelectModel = {},
            onToggleFavorite = {},
            onCustomModelDraft = {},
            onAddCustomModel = {},
            onRemoveCustomModel = {},
            onToggleAutoRoute = {},
            onOpenRouterKey = {},
            onSaveOpenRouterKey = {},
            onInstall = {},
            onSignIn = {},
            onUse = { _, _ -> },
            onOpenByok = {},
            onRetry = {},
            onRefresh = {},
            onRefreshUsage = {},
            onOpenDocs = {}
        )
    }
}
