package dev.pocket.agent

import android.content.Context
import android.view.View
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import java.util.function.IntConsumer
import kotlin.math.roundToInt

data class DockTabItem(
    val label: String,
    val icon: Int,
    val selectedIcon: Int
)

val DockTabs = listOf(
    DockTabItem("Home", R.drawable.phosphor_house_regular, R.drawable.phosphor_house_fill),
    DockTabItem("Marketplace", R.drawable.phosphor_storefront_regular, R.drawable.phosphor_storefront_fill),
    DockTabItem("Browser", R.drawable.phosphor_globe_regular, R.drawable.phosphor_globe_fill),
    DockTabItem("Terminal", R.drawable.phosphor_terminal_window_regular, R.drawable.phosphor_terminal_window_fill),
    DockTabItem("Settings", R.drawable.phosphor_gear_six_regular, R.drawable.phosphor_gear_six_fill)
)

val WorkspaceTabs = listOf(
    DockTabItem("Chat", R.drawable.phosphor_chat_circle_regular, R.drawable.phosphor_chat_circle_fill),
    DockTabItem("Browser", R.drawable.phosphor_globe_regular, R.drawable.phosphor_globe_fill),
    DockTabItem("Terminal", R.drawable.phosphor_terminal_window_regular, R.drawable.phosphor_terminal_window_fill),
    DockTabItem("Files", R.drawable.phosphor_folder_open_regular, R.drawable.phosphor_folder_open_fill)
)

/**
 * Glisse-style floating TabBar (0kzh/glisse src/tab-bar.tsx):
 * A floating Glisse glass capsule with a spring-animated sliding optical lens pill
 * that glides smoothly to the selected tab.
 */
@Composable
fun GlassDockBar(
    dark: Boolean = true,
    selectedIndex: Int = 0,
    onTabSelected: (Int) -> Unit = {},
    tabs: List<DockTabItem> = DockTabs,
    compact: Boolean = false
) {
    val safeIndex = selectedIndex.coerceIn(0, (tabs.size - 1).coerceAtLeast(0))
    val lensFraction by animateFloatAsState(
        targetValue = safeIndex.toFloat(),
        animationSpec = spring(
            dampingRatio = 0.74f,
            stiffness = 430f
        ),
        label = "glisseTabLens"
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, top = if (compact) 6.dp else 14.dp, end = 14.dp, bottom = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .widthIn(max = if (compact) 280.dp else 308.dp)
                .fillMaxWidth()
                .shadow(
                    elevation = if (!dark) 4.dp else if (compact) 8.dp else 18.dp,
                    shape = RoundedCornerShape(32.dp),
                    spotColor = if (dark) Color(0xCC000000) else Color(0x22000000)
                )
                .glisseGlass(
                    dark = dark,
                    corner = 32.dp,
                    variant = GlisseVariant.Regular,
                    interactiveScale = false
                )
                .padding(4.dp)
                .height(if (compact) 40.dp else 56.dp)
        ) {
            val count = tabs.size.coerceAtLeast(1)
            val slotWidth = maxWidth / count
            val slotWidthPx = with(androidx.compose.ui.platform.LocalDensity.current) { slotWidth.toPx() }

            // Glisse sliding optical lens pill behind the active tab
            Box(
                modifier = Modifier
                    .offset { IntOffset((lensFraction * slotWidthPx).roundToInt(), 0) }
                    .width(slotWidth)
                    .fillMaxHeight()
                    .glisseGlass(
                        dark = dark,
                        corner = 26.dp,
                        variant = GlisseVariant.Lens,
                        interactiveScale = false
                    )
            )

            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                tabs.forEachIndexed { index, tab ->
                    val selected = index == safeIndex
                    val interaction = remember { MutableInteractionSource() }
                    val pressed by interaction.collectIsPressedAsState()
                    val iconScale by animateFloatAsState(
                        targetValue = when {
                            pressed -> 0.90f
                            selected -> 1.06f
                            else -> 1f
                        },
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = 500f
                        ),
                        label = "tabIconScale"
                    )
                    val contentTint = when {
                        selected && dark -> Color.White
                        selected && !dark -> Color(0xFF0088FF)
                        dark -> Color.White.copy(alpha = 0.78f)
                        else -> Color(0xFF18181B).copy(alpha = 0.72f)
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(26.dp))
                            .semantics {
                                contentDescription = tab.label
                                role = Role.Tab
                            }
                            .clickable(
                                interactionSource = interaction,
                                indication = null
                            ) {
                                onTabSelected(index)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(if (selected) tab.selectedIcon else tab.icon),
                            contentDescription = null,
                            tint = contentTint,
                            modifier = Modifier
                                .size(if (compact) 20.dp else 24.dp)
                                .graphicsLayer {
                                    scaleX = iconScale
                                    scaleY = iconScale
                                }
                        )
                    }
                }
            }
        }
    }
}

/** Glisse Liquid Glass tab dock with sliding optical lens pill. */
object GlassDock {
    @JvmStatic
    fun create(context: Context, dark: Boolean, selected: Int, action: IntConsumer): View =
        createDock(context, dark, selected, DockTabs, action)

    @JvmStatic
    fun createWorkspace(context: Context, dark: Boolean, selected: Int, action: IntConsumer): View =
        createDock(context, dark, selected, WorkspaceTabs, action)

    private fun createDock(context: Context, dark: Boolean, selected: Int, tabs: List<DockTabItem>, action: IntConsumer): View =
        ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                PockoTheme(darkTheme = dark) {
                    GlassDockBar(
                        dark = dark,
                        selectedIndex = selected,
                        onTabSelected = { action.accept(it) },
                        tabs = tabs,
                        compact = tabs == WorkspaceTabs
                    )
                }
            }
        }
}

@Preview(name = "Glisse Dock - Dark Mode", showBackground = true, backgroundColor = 0xFF090A0F)
@Composable
private fun PreviewGlassDockDark() {
    PockoTheme(darkTheme = true) {
        Box(modifier = Modifier.padding(16.dp)) {
            GlassDockBar(dark = true, selectedIndex = 0)
        }
    }
}

@Preview(name = "Glisse Dock - Light Mode", showBackground = true, backgroundColor = 0xFFF8FAFC)
@Composable
private fun PreviewGlassDockLight() {
    PockoTheme(darkTheme = false) {
        Box(modifier = Modifier.padding(16.dp)) {
            GlassDockBar(dark = false, selectedIndex = 1)
        }
    }
}
