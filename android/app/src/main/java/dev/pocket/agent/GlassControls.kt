package dev.pocket.agent

import android.app.Dialog
import androidx.activity.ComponentActivity
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Unified Glisse Liquid Glass modifier for Compose navigation and native controls. */
internal fun Modifier.pockoGlass(
    dark: Boolean,
    corner: Dp,
    primary: Boolean = false,
    pressed: Boolean = false,
    touchX: Float = -1f,
    touchY: Float = -1f,
    interactiveScale: Boolean = true
): Modifier = glisseGlass(
    dark = dark,
    corner = corner,
    variant = if (primary) GlisseVariant.Filled else GlisseVariant.Regular,
    pressed = pressed,
    touchX = touchX,
    touchY = touchY,
    interactiveScale = interactiveScale
)

object GlassControls {
    @JvmStatic
    fun bindPopup(view: View, owner: ComponentActivity) {
        view.setViewTreeLifecycleOwner(owner)
        view.setViewTreeSavedStateRegistryOwner(owner)
        // Compose resolves its window recomposer from PopupDecorView, above the
        // content view. Bind that root before the Compose children attach.
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                v.rootView.setViewTreeLifecycleOwner(owner)
                v.rootView.setViewTreeSavedStateRegistryOwner(owner)
            }
            override fun onViewDetachedFromWindow(v: View) = Unit
        })
    }

    @JvmStatic
    fun bindDialog(dialog: Dialog, owner: ComponentActivity) {
        dialog.window?.decorView?.apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
        }
    }

    /** Keep native text input, accessibility and click handling above a Glisse glass layer. */
    @JvmStatic
    fun wrap(content: View, corner: Float, primary: Boolean): View {
        val outerParams = content.layoutParams
        content.background = null
        content.elevation = 0f
        content.translationZ = 0f
        content.stateListAnimator = null
        if (content is AgentIcon) content.setIconTint(if (primary) android.graphics.Color.WHITE else AgentStyle.TEXT)
        return GlassControlFrame(content, corner, primary).apply { if (outerParams != null) layoutParams = outerParams }
    }
}

private class GlassControlFrame(content: View, corner: Float, primary: Boolean) : FrameLayout(content.context) {
    private val pressed = mutableStateOf(false)
    private val touchX = mutableFloatStateOf(-1f)
    private val touchY = mutableFloatStateOf(-1f)

    private val glass = ComposeView(context).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        isFocusable = false
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool)
        setContent {
            Box(
                Modifier
                    .fillMaxSize()
                    .pockoGlass(
                        dark = AgentStyle.dark,
                        corner = corner.dp,
                        primary = primary,
                        pressed = pressed.value,
                        touchX = touchX.floatValue,
                        touchY = touchY.floatValue
                    )
            )
        }
    }

    init {
        elevation = 0f
        translationZ = 0f
        stateListAnimator = null
        clipChildren = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        // A zero-sized layout param keeps the decorative layer out of wrap-content sizing.
        addView(glass, LayoutParams(0, 0))
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        glass.measure(
            MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY)
        )
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                touchX.floatValue = event.x
                touchY.floatValue = event.y
                if (event.actionMasked == MotionEvent.ACTION_DOWN) pressed.value = true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pressed.value = false
            }
        }
        return super.dispatchTouchEvent(event)
    }
}
