package org.jetbrains.jewel.ui.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.ZeroCornerSize
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup as ComposePopup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import java.awt.Shape
import org.jetbrains.jewel.foundation.InternalJewelApi
import org.jetbrains.jewel.foundation.JewelFlags
import org.jetbrains.jewel.foundation.shortcut.LocalJewelShortcutHost

private val LocalPopupOwnerWindowInfo = staticCompositionLocalOf<WindowInfo?> { null }

internal val LocalPopupFocusable: ProvidableCompositionLocal<Boolean> = compositionLocalOf { true }

/**
 * Displays a popup with the provided content at a position determined by the given [PopupPositionProvider].
 *
 * This function behavior is influenced by the 'jewel.customPopupRender' system property. If set to `true`, it allows
 * using a custom popup rendering implementation; otherwise, it defaults to the standard Compose popup.
 *
 * If running on the IntelliJ Platform and setting the [JewelFlags.useCustomPopupRenderer] property to `true`, the
 * plugin will use the JBPopup implementation for rendering popups. This is useful if your composable content is small,
 * but you need to display a popup that is bigger than the component size.
 *
 * @param popupPositionProvider Determines the position of the popup on the screen.
 * @param onDismissRequest Callback invoked when a dismiss event is requested, typically when the popup is dismissed.
 * @param properties Configuration parameters for the popup, such as whether it should consume touch events or focusable
 *   behavior.
 * @param onPreviewKeyEvent Callback invoked for key events before they are dispatched to children. Return `true` to
 *   consume the event.
 * @param onKeyEvent Callback invoked for key events after they are dispatched to children. Return `true` to consume the
 *   event.
 * @param content The composable content to be displayed inside the popup.
 */
@Deprecated(message = "Please use the overload with windowShape.", level = DeprecationLevel.HIDDEN)
@Composable
public fun Popup(
    popupPositionProvider: PopupPositionProvider,
    onDismissRequest: (() -> Unit)? = null,
    properties: PopupProperties = PopupProperties(),
    onPreviewKeyEvent: ((KeyEvent) -> Boolean)? = null,
    onKeyEvent: ((KeyEvent) -> Boolean)? = null,
    content: @Composable () -> Unit,
) {
    Popup(
        popupPositionProvider,
        ZeroCornerSize,
        onDismissRequest?.ignoringInputMode(),
        properties,
        onPreviewKeyEvent,
        onKeyEvent,
        null,
        content,
    )
}

/**
 * Displays a popup with the provided content at a position determined by the given [PopupPositionProvider].
 *
 * This function behavior is influenced by the 'jewel.customPopupRender' system property. If set to `true`, it allows
 * using a custom popup rendering implementation; otherwise, it defaults to the standard Compose popup.
 *
 * If running on the IntelliJ Platform and setting the [JewelFlags.useCustomPopupRenderer] property to `true`, the
 * plugin will use the JBPopup implementation for rendering popups. This is useful if your composable content is small,
 * but you need to display a popup that is bigger than the component size.
 *
 * @param popupPositionProvider Determines the position of the popup on the screen.
 * @param onDismissRequest Callback invoked when a dismiss event is requested. It receives the [InputMode] that caused
 *   the dismissal: [InputMode.Keyboard] when a key did, [InputMode.Touch] when a pointer or a lost window focus did. A
 *   menu needs this to tell the two apart, because it refuses a pointer dismissal while the pointer hovers the item
 *   that opened it.
 * @param properties Configuration parameters for the popup, such as whether it should consume touch events or focusable
 *   behavior.
 * @param onPreviewKeyEvent Callback invoked for key events before they are dispatched to children. Return `true` to
 *   consume the event.
 * @param onKeyEvent Callback invoked for key events after they are dispatched to children. Return `true` to consume the
 *   event.
 * @param windowShape An optional factory that produces the [Shape] used to clip the native popup window. The lambda
 *   receives the window's measured size in AWT logical units and **must** return a shape in the same coordinate system.
 *   Only applied by JDialogRenderer when `useCustomPopupRenderer = true` and the panel is not transparent (be it by
 *   enabling `compose.interop.blending` or setting the alpha channel of the panel's background to 0); all other
 *   renderers ignore it. When null, window clipping falls back to the `cornerSize`-based rounded corners (via JBR) if
 *   the platform supports it.
 * @param content The composable content to be displayed inside the popup.
 */
@Composable
public fun Popup(
    popupPositionProvider: PopupPositionProvider,
    onDismissRequest: ((inputMode: InputMode) -> Unit)? = null,
    properties: PopupProperties = PopupProperties(),
    onPreviewKeyEvent: ((KeyEvent) -> Boolean)? = null,
    onKeyEvent: ((KeyEvent) -> Boolean)? = null,
    windowShape: ((IntSize) -> Shape)? = null,
    content: @Composable () -> Unit,
) {
    Popup(
        popupPositionProvider,
        ZeroCornerSize,
        onDismissRequest,
        properties,
        onPreviewKeyEvent,
        onKeyEvent,
        windowShape,
        content,
    )
}

/**
 * Displays a popup with the provided content at a position determined by the given [PopupPositionProvider].
 *
 * This function behavior is influenced by the 'jewel.customPopupRender' system property. If set to `true`, it allows
 * using a custom popup rendering implementation; otherwise, it defaults to the standard Compose popup.
 *
 * If running on the IntelliJ Platform and setting the [JewelFlags.useCustomPopupRenderer] property to `true`, the
 * plugin will use the JBPopup implementation for rendering popups. This is useful if your composable content is small,
 * but you need to display a popup that is bigger than the component size.
 *
 * @param popupPositionProvider Determines the position of the popup on the screen.
 * @param cornerSize The size of the popup's rounded corners. This value gets ignored if the popup's implementation used
 *   is the default Compose popup.
 * @param onDismissRequest Callback invoked when a dismiss event is requested, typically when the popup is dismissed.
 * @param properties Configuration parameters for the popup, such as whether it should consume touch events or focusable
 *   behavior.
 * @param onPreviewKeyEvent Callback invoked for key events before they are dispatched to children. Return `true` to
 *   consume the event.
 * @param onKeyEvent Callback invoked for key events after they are dispatched to children. Return `true` to consume the
 *   event.
 * @param content The composable content to be displayed inside the popup.
 */
@Deprecated(message = "Please use the overload with windowShape.", level = DeprecationLevel.HIDDEN)
@Composable
public fun Popup(
    popupPositionProvider: PopupPositionProvider,
    cornerSize: CornerSize,
    onDismissRequest: (() -> Unit)? = null,
    properties: PopupProperties = PopupProperties(),
    onPreviewKeyEvent: ((KeyEvent) -> Boolean)? = null,
    onKeyEvent: ((KeyEvent) -> Boolean)? = null,
    content: @Composable () -> Unit,
) {
    Popup(
        popupPositionProvider,
        cornerSize,
        onDismissRequest?.ignoringInputMode(),
        properties,
        onPreviewKeyEvent,
        onKeyEvent,
        windowShape = null,
        content,
    )
}

/**
 * Displays a popup with the provided content at a position determined by the given [PopupPositionProvider].
 *
 * This function behavior is influenced by the 'jewel.customPopupRender' system property. If set to `true`, it allows
 * using a custom popup rendering implementation; otherwise, it defaults to the standard Compose popup.
 *
 * If running on the IntelliJ Platform and setting the [JewelFlags.useCustomPopupRenderer] property to `true`, the
 * plugin will use the JBPopup implementation for rendering popups. This is useful if your composable content is small,
 * but you need to display a popup that is bigger than the component size.
 *
 * @param popupPositionProvider Determines the position of the popup on the screen.
 * @param cornerSize The size of the popup's rounded corners. This value gets ignored if the popup's implementation used
 *   is the default Compose popup.
 * @param onDismissRequest Callback invoked when a dismiss event is requested. It receives the [InputMode] that caused
 *   the dismissal: [InputMode.Keyboard] when a key did, [InputMode.Touch] when a pointer or a lost window focus did. A
 *   menu needs this to tell the two apart, because it refuses a pointer dismissal while the pointer hovers the item
 *   that opened it.
 * @param properties Configuration parameters for the popup, such as whether it should consume touch events or focusable
 *   behavior.
 * @param onPreviewKeyEvent Callback invoked for key events before they are dispatched to children. Return `true` to
 *   consume the event.
 * @param onKeyEvent Callback invoked for key events after they are dispatched to children. Return `true` to consume the
 *   event.
 * @param windowShape An optional factory that produces the [Shape] used to clip the native popup window. The lambda
 *   receives the window's measured size in AWT logical units and must return a shape in the same coordinate system.
 *   Only applied by `JDialogRenderer` when `useCustomPopupRenderer = true` and the panel is not transparent (be it by
 *   enabling `compose.interop.blending` or setting the alpha channel of the panel's background to 0); all other
 *   renderers ignore it. When null, window clipping falls back to the `cornerSize`-based rounded corners (via JBR) if
 *   the platform supports it.
 * @param content The composable content to be displayed inside the popup.
 */
@OptIn(InternalJewelApi::class)
@Suppress("ModifierMissing")
@Composable
public fun Popup(
    popupPositionProvider: PopupPositionProvider,
    cornerSize: CornerSize,
    onDismissRequest: ((inputMode: InputMode) -> Unit)? = null,
    properties: PopupProperties = PopupProperties(),
    onPreviewKeyEvent: ((KeyEvent) -> Boolean)? = null,
    onKeyEvent: ((KeyEvent) -> Boolean)? = null,
    windowShape: ((IntSize) -> Shape)? = null,
    content: @Composable () -> Unit,
) {
    val shortcutHost = LocalJewelShortcutHost.current
    val ownerWindowInfo = LocalPopupOwnerWindowInfo.current ?: LocalWindowInfo.current
    val combinedOnPreviewKeyEvent: ((KeyEvent) -> Boolean)? =
        if (shortcutHost == null || !properties.focusable) {
            onPreviewKeyEvent
        } else {
            { event -> shortcutHost.onPopupPreviewKeyEvent(event) || (onPreviewKeyEvent?.invoke(event) == true) }
        }
    val combinedOnKeyEvent: ((KeyEvent) -> Boolean)? =
        if (shortcutHost == null || !properties.focusable) {
            onKeyEvent
        } else {
            { event -> (onKeyEvent?.invoke(event) == true) || shortcutHost.onPopupUnhandledKeyEvent(event) }
        }
    val rootContent: @Composable () -> Unit =
        if (shortcutHost == null || !properties.focusable) {
            content
        } else {
            {
                CompositionLocalProvider(LocalPopupOwnerWindowInfo provides ownerWindowInfo) {
                    Box(
                        modifier = shortcutHost.popupResolverRootModifier(ownerWindowInfo),
                        propagateMinConstraints = true,
                    ) {
                        content()
                    }
                }
            }
        }
    val wrappedContent: @Composable () -> Unit = {
        CompositionLocalProvider(LocalPopupFocusable provides properties.focusable, content = rootContent)
    }

    DisableSelection {
        if (JewelFlags.useCustomPopupRenderer) {
            LocalPopupRenderer.current.Popup(
                popupPositionProvider = popupPositionProvider,
                properties = properties,
                onDismissRequest = onDismissRequest,
                onPreviewKeyEvent = combinedOnPreviewKeyEvent,
                onKeyEvent = combinedOnKeyEvent,
                cornerSize = cornerSize,
                windowShape = windowShape,
                content = wrappedContent,
            )
        } else {
            ComposePopup(
                popupPositionProvider = popupPositionProvider,
                onDismissRequest = onDismissRequest?.let { dismiss -> { dismiss(InputMode.Touch) } },
                properties = properties,
                onPreviewKeyEvent = combinedOnPreviewKeyEvent,
                onKeyEvent = combinedOnKeyEvent,
                content = wrappedContent,
            )
        }
    }
}

@Deprecated(message = "Use the overload that reports the dismissal InputMode.", level = DeprecationLevel.HIDDEN)
@Composable
public fun Popup(
    popupPositionProvider: PopupPositionProvider,
    onDismissRequest: (() -> Unit)? = null,
    properties: PopupProperties = PopupProperties(),
    onPreviewKeyEvent: ((KeyEvent) -> Boolean)? = null,
    onKeyEvent: ((KeyEvent) -> Boolean)? = null,
    windowShape: ((IntSize) -> Shape)? = null,
    content: @Composable () -> Unit,
) {
    Popup(
        popupPositionProvider = popupPositionProvider,
        onDismissRequest = onDismissRequest?.ignoringInputMode(),
        properties = properties,
        onPreviewKeyEvent = onPreviewKeyEvent,
        onKeyEvent = onKeyEvent,
        windowShape = windowShape,
        content = content,
    )
}

@Deprecated(message = "Use the overload that reports the dismissal InputMode.", level = DeprecationLevel.HIDDEN)
@Composable
public fun Popup(
    popupPositionProvider: PopupPositionProvider,
    cornerSize: CornerSize,
    onDismissRequest: (() -> Unit)? = null,
    properties: PopupProperties = PopupProperties(),
    onPreviewKeyEvent: ((KeyEvent) -> Boolean)? = null,
    onKeyEvent: ((KeyEvent) -> Boolean)? = null,
    windowShape: ((IntSize) -> Shape)? = null,
    content: @Composable () -> Unit,
) {
    Popup(
        popupPositionProvider = popupPositionProvider,
        cornerSize = cornerSize,
        onDismissRequest = onDismissRequest?.ignoringInputMode(),
        properties = properties,
        onPreviewKeyEvent = onPreviewKeyEvent,
        onKeyEvent = onKeyEvent,
        windowShape = windowShape,
        content = content,
    )
}

/**
 * Interface responsible for rendering a popup with composable content. This can be used for overriding the default
 * popup rendering behavior in Compose, within the context of the Jewel UI library.
 *
 * This interface implementation must then be provided via the [LocalPopupRenderer] composition local, and enable the
 * [JewelFlags.useCustomPopupRenderer] flag to use it.
 */
public interface PopupRenderer {
    @Deprecated(
        message = "Implement the overload whose onDismissRequest reports the dismissal InputMode.",
        replaceWith =
            ReplaceWith(
                "Popup(popupPositionProvider, properties, " +
                    "onDismissRequest?.let { dismiss -> { _: InputMode -> dismiss() } }, " +
                    "onPreviewKeyEvent, onKeyEvent, cornerSize, windowShape = null, content)",
                "androidx.compose.ui.input.InputMode",
            ),
    )
    @Composable
    public fun Popup(
        popupPositionProvider: PopupPositionProvider,
        properties: PopupProperties,
        onDismissRequest: (() -> Unit)?,
        onPreviewKeyEvent: ((KeyEvent) -> Boolean)?,
        onKeyEvent: ((KeyEvent) -> Boolean)?,
        cornerSize: CornerSize,
        content: @Composable () -> Unit,
    ) {
        error("A PopupRenderer must override one of the Popup overloads.")
    }

    @Deprecated(
        message = "Implement the overload whose onDismissRequest reports the dismissal InputMode.",
        replaceWith =
            ReplaceWith(
                "Popup(popupPositionProvider, properties, " +
                    "onDismissRequest?.let { dismiss -> { _: InputMode -> dismiss() } }, " +
                    "onPreviewKeyEvent, onKeyEvent, cornerSize, windowShape, content)",
                "androidx.compose.ui.input.InputMode",
            ),
    )
    @Composable
    public fun Popup(
        popupPositionProvider: PopupPositionProvider,
        properties: PopupProperties,
        onDismissRequest: (() -> Unit)?,
        onPreviewKeyEvent: ((KeyEvent) -> Boolean)?,
        onKeyEvent: ((KeyEvent) -> Boolean)?,
        cornerSize: CornerSize,
        windowShape: ((IntSize) -> Shape)?,
        content: @Composable () -> Unit,
    ) {
        @Suppress("DEPRECATION")
        Popup(
            popupPositionProvider = popupPositionProvider,
            properties = properties,
            onDismissRequest = onDismissRequest,
            onPreviewKeyEvent = onPreviewKeyEvent,
            onKeyEvent = onKeyEvent,
            cornerSize = cornerSize,
            content = content,
        )
    }

    /**
     * Compatibility overload without native window-shape support. Implement the shaped overload instead.
     *
     * Parameters match the shaped overload.
     */
    @Deprecated(message = "Please use the overload with windowShape.")
    @Composable
    public fun Popup(
        popupPositionProvider: PopupPositionProvider,
        properties: PopupProperties,
        onDismissRequest: ((inputMode: InputMode) -> Unit)?,
        onPreviewKeyEvent: ((KeyEvent) -> Boolean)?,
        onKeyEvent: ((KeyEvent) -> Boolean)?,
        cornerSize: CornerSize,
        content: @Composable () -> Unit,
    ) {
        // Reaches a renderer that implements only the overloads without an input mode. It cannot tell a key from
        // a pointer, so it reports the pointer mode that every caller assumed before the input mode existed.
        @Suppress("DEPRECATION")
        Popup(
            popupPositionProvider = popupPositionProvider,
            properties = properties,
            onDismissRequest = onDismissRequest?.reportingTouch(),
            onPreviewKeyEvent = onPreviewKeyEvent,
            onKeyEvent = onKeyEvent,
            cornerSize = cornerSize,
            content = content,
        )
    }

    /**
     * Renders a popup, optionally clipping its native window to [windowShape]. Only native-window renderers apply the
     * shape; the default fallback delegates to the deprecated overload and drops it.
     *
     * @param popupPositionProvider Determines the popup position.
     * @param properties Popup focus and dismissal behavior.
     * @param onDismissRequest Callback invoked when dismissal is requested. It receives the [InputMode] that caused the
     *   dismissal: [InputMode.Keyboard] when a key did, [InputMode.Touch] when a pointer or a lost window focus did. A
     *   menu needs this to tell the two apart, because it refuses a pointer dismissal while the pointer hovers the item
     *   that opened it.
     * @param onPreviewKeyEvent Preview key handler; return `true` to consume an event. A handler that returns `false`
     *   must have no side effect. A renderer can pass the same key to the popup content next, which repeats the effect.
     * @param onKeyEvent Key handler; return `true` to consume an event. A handler that returns `false` must have no
     *   side effect, for the same reason.
     * @param cornerSize Popup corner size.
     * @param windowShape Native shape factory in AWT logical units, or `null` for the default shape.
     * @param content Popup content.
     */
    @Composable
    public fun Popup(
        popupPositionProvider: PopupPositionProvider,
        properties: PopupProperties,
        onDismissRequest: ((inputMode: InputMode) -> Unit)?,
        onPreviewKeyEvent: ((KeyEvent) -> Boolean)?,
        onKeyEvent: ((KeyEvent) -> Boolean)?,
        cornerSize: CornerSize,
        windowShape: ((IntSize) -> Shape)? = null,
        content: @Composable () -> Unit,
    ) {
        // Delegates to the shaped overload without an input mode, so a renderer that implements it still receives
        // windowShape. Such a renderer cannot tell a key from a pointer, so it reports the pointer mode.
        @Suppress("DEPRECATION")
        Popup(
            popupPositionProvider = popupPositionProvider,
            properties = properties,
            onDismissRequest = onDismissRequest?.reportingTouch(),
            onPreviewKeyEvent = onPreviewKeyEvent,
            onKeyEvent = onKeyEvent,
            cornerSize = cornerSize,
            windowShape = windowShape,
            content = content,
        )
    }

    /** Companion object for [PopupRenderer]. Currently empty; kept as an extension point for extension functions. */
    public companion object
}

private fun (() -> Unit).ignoringInputMode(): (InputMode) -> Unit = { this() }

private fun ((InputMode) -> Unit).reportingTouch(): () -> Unit = { this(InputMode.Touch) }

/**
 * Provides a custom [PopupRenderer] implementation for rendering popups in the Jewel UI library.
 *
 * Note that the value will only be used if the [JewelFlags.useCustomPopupRenderer] flag is set to `true`.
 */
public val LocalPopupRenderer: ProvidableCompositionLocal<PopupRenderer> = staticCompositionLocalOf {
    DefaultPopupRenderer
}

private object DefaultPopupRenderer : PopupRenderer {
    @Deprecated(
        "Please use the overload with windowShape.",
        ReplaceWith(
            "Popup(popupPositionProvider, properties, onDismissRequest, onPreviewKeyEvent, onKeyEvent, cornerSize, " +
                "windowShape = null, content)",
            "org.jetbrains.jewel.ui.component.DefaultPopupRenderer.Popup",
        ),
    )
    @Composable
    override fun Popup(
        popupPositionProvider: PopupPositionProvider,
        properties: PopupProperties,
        onDismissRequest: ((inputMode: InputMode) -> Unit)?,
        onPreviewKeyEvent: ((KeyEvent) -> Boolean)?,
        onKeyEvent: ((KeyEvent) -> Boolean)?,
        cornerSize: CornerSize,
        content: @Composable () -> Unit,
    ) {
        Popup(
            popupPositionProvider = popupPositionProvider,
            properties = properties,
            onDismissRequest = onDismissRequest,
            onPreviewKeyEvent = onPreviewKeyEvent,
            onKeyEvent = onKeyEvent,
            cornerSize = cornerSize,
            windowShape = null,
            content = content,
        )
    }

    @Composable
    override fun Popup(
        popupPositionProvider: PopupPositionProvider,
        properties: PopupProperties,
        onDismissRequest: ((inputMode: InputMode) -> Unit)?,
        onPreviewKeyEvent: ((KeyEvent) -> Boolean)?,
        onKeyEvent: ((KeyEvent) -> Boolean)?,
        cornerSize: CornerSize,
        windowShape: ((IntSize) -> Shape)?,
        content: @Composable () -> Unit,
    ) {
        // Compose popups are rendered in the owner window and do not support native window shapes, so
        // windowShape is ignored.
        ComposePopup(
            popupPositionProvider = popupPositionProvider,
            onDismissRequest = onDismissRequest?.let { dismiss -> { dismiss(InputMode.Touch) } },
            properties = properties,
            onPreviewKeyEvent = onPreviewKeyEvent,
            onKeyEvent = onKeyEvent,
            content = content,
        )
    }
}

internal fun handlePopupMenuOnKeyEvent(
    keyEvent: KeyEvent,
    focusManager: FocusManager,
    inputModeManager: InputModeManager,
    menuController: MenuController,
): Boolean {
    // When a shortcut host is installed, MenuContent registers only unrepresentable strokes (e.g. key-release
    // or AltGraph) in menuController while representable press strokes live in the host menu scope, so this
    // lookup is strictly disjoint and never races with host dispatch.
    menuController.findAndExecuteShortcut(composeKeyEventToSwingKeyStroke(keyEvent))?.let {
        return it
    }
    return keyEvent.type == KeyEventType.KeyDown &&
        when (keyEvent.key) {
            Key.DirectionDown -> {
                inputModeManager.requestInputMode(InputMode.Keyboard)
                focusManager.moveFocus(FocusDirection.Next)
                true
            }

            Key.DirectionUp -> {
                inputModeManager.requestInputMode(InputMode.Keyboard)
                focusManager.moveFocus(FocusDirection.Previous)
                true
            }

            Key.Escape -> {
                inputModeManager.requestInputMode(InputMode.Keyboard)
                menuController.closeAll(InputMode.Keyboard, true)
                true
            }

            Key.DirectionLeft -> {
                if (menuController.isSubmenu()) {
                    inputModeManager.requestInputMode(InputMode.Keyboard)
                    menuController.close(InputMode.Keyboard)
                    true
                } else {
                    false
                }
            }

            else -> false
        }
}

@Immutable
internal data class AnchorVerticalMenuPositionProvider(
    val contentOffset: DpOffset,
    val contentMargin: PaddingValues,
    val alignment: Alignment.Horizontal,
    val density: Density,
    val onPopupPositionDecided: (Alignment.Vertical) -> Unit = {},
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val topMargin = with(density) { contentMargin.calculateTopPadding().roundToPx() }
        val bottomMargin = with(density) { contentMargin.calculateBottomPadding().roundToPx() }
        val leftMargin = with(density) { contentMargin.calculateLeftPadding(layoutDirection).roundToPx() }
        val rightMargin = with(density) { contentMargin.calculateRightPadding(layoutDirection).roundToPx() }

        val windowSpaceBounds =
            IntRect(
                left = leftMargin,
                top = topMargin,
                right = windowSize.width - rightMargin,
                bottom = windowSize.height - bottomMargin,
            )

        // The content offset specified using the dropdown offset parameter.
        val contentOffsetX =
            with(density) { contentOffset.x.roundToPx() * if (layoutDirection == LayoutDirection.Ltr) 1 else -1 }
        val contentOffsetY = with(density) { contentOffset.y.roundToPx() }

        // Compute horizontal position.
        val x =
            anchorBounds.left +
                alignment.align(popupContentSize.width, anchorBounds.width, layoutDirection) +
                contentOffsetX

        // Compute vertical position.
        val aboveSpacing = anchorBounds.top - contentOffsetY - topMargin
        val belowSpacing = windowSize.height - anchorBounds.bottom - contentOffsetY - bottomMargin

        // When the space below is large enough,
        // or the space below is larger than the space above,
        // the dropdown menu is displayed below by default.
        val y =
            if (belowSpacing > popupContentSize.height || belowSpacing >= aboveSpacing) {
                onPopupPositionDecided(Alignment.Bottom)
                anchorBounds.bottom + contentOffsetY
            } else {
                onPopupPositionDecided(Alignment.Top)
                anchorBounds.top - contentOffsetY - popupContentSize.height
            }

        val popupBounds =
            IntRect(x, y, x + popupContentSize.width, y + popupContentSize.height).constrainedIn(windowSpaceBounds)

        return IntOffset(popupBounds.left, popupBounds.top)
    }
}

@Immutable
internal data class AnchorHorizontalMenuPositionProvider(
    val contentOffset: DpOffset,
    val contentMargin: PaddingValues,
    val alignment: Alignment.Vertical,
    val density: Density,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val topMargin = with(density) { contentMargin.calculateTopPadding().roundToPx() }
        val bottomMargin = with(density) { contentMargin.calculateBottomPadding().roundToPx() }
        val leftMargin = with(density) { contentMargin.calculateLeftPadding(layoutDirection).roundToPx() }
        val rightMargin = with(density) { contentMargin.calculateRightPadding(layoutDirection).roundToPx() }

        val windowSpaceBounds =
            IntRect(
                left = leftMargin,
                top = topMargin,
                right = windowSize.width - rightMargin,
                bottom = windowSize.height - bottomMargin,
            )

        // The content offset specified using the dropdown offset parameter.
        val contentOffsetX = with(density) { roundToPxSymmetric(contentOffset.x) }
        val contentOffsetY = with(density) { roundToPxSymmetric(contentOffset.y) }

        // Compute vertical position.
        val y = anchorBounds.top + alignment.align(popupContentSize.height, anchorBounds.height) + contentOffsetY

        // Compute horizontal position.
        val leftSpacing = anchorBounds.left - contentOffsetX - windowSpaceBounds.left
        val rightSpacing = windowSpaceBounds.right - anchorBounds.right - contentOffsetX

        val x =
            if (rightSpacing > popupContentSize.width || rightSpacing >= leftSpacing) {
                anchorBounds.right + contentOffsetX
            } else {
                anchorBounds.left - contentOffsetX - popupContentSize.width
            }

        val popupBounds =
            IntRect(x, y, x + popupContentSize.width, y + popupContentSize.height).constrainedIn(windowSpaceBounds)

        return IntOffset(popupBounds.left, popupBounds.top)
    }
}

private fun Density.roundToPxSymmetric(dp: Dp): Int = if (dp < 0.dp) -(-dp).roundToPx() else dp.roundToPx()

internal fun IntRect.constrainedIn(rect: IntRect): IntRect {
    var x = left
    if (right > rect.right) {
        x = rect.right - width
    }
    if (x < rect.left) {
        x = rect.left
    }

    var y = top
    if (bottom > rect.bottom) {
        y = rect.bottom - height
    }
    if (y < rect.top) {
        y = rect.top
    }

    return IntRect(x, y, x + width, y + height)
}
