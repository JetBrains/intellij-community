package org.jetbrains.jewel.bridge.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalUriHandler
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.jewel.bridge.BridgeMessageResourceResolver
import org.jetbrains.jewel.bridge.BridgePainterHintsProvider
import org.jetbrains.jewel.bridge.BridgePlatformCursorController
import org.jetbrains.jewel.bridge.BridgeTypography
import org.jetbrains.jewel.bridge.BridgeUriHandler
import org.jetbrains.jewel.bridge.SwingBridgeReader
import org.jetbrains.jewel.bridge.SwingBridgeReader.BridgeThemeData
import org.jetbrains.jewel.bridge.clipboard.JewelBridgeClipboard
import org.jetbrains.jewel.bridge.icon.BridgeNewUiChecker
import org.jetbrains.jewel.bridge.ideScaleLocals
import org.jetbrains.jewel.bridge.menuShortcut.BridgeMenuItemShortcutHintProvider
import org.jetbrains.jewel.bridge.menuShortcut.BridgeMenuItemShortcutProvider
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.theme.LocalForcedIconVariant
import org.jetbrains.jewel.ui.ComponentStyling
import org.jetbrains.jewel.ui.LocalMenuItemShortcutHintProvider
import org.jetbrains.jewel.ui.LocalMenuItemShortcutProvider
import org.jetbrains.jewel.ui.LocalTypography
import org.jetbrains.jewel.ui.icon.LocalNewUiChecker
import org.jetbrains.jewel.ui.painter.LocalPainterHintsProvider
import org.jetbrains.jewel.ui.platform.LocalPlatformCursorController
import org.jetbrains.jewel.ui.theme.BaseJewelTheme
import org.jetbrains.jewel.ui.util.LocalMessageResourceResolverProvider

private val bridgeThemeReader by lazy { SwingBridgeReader() }

/**
 * Entry-point composable for using Jewel inside an IntelliJ Platform plugin. Reads the current IntelliJ theme via
 * [SwingBridgeReader] and applies it as a [BaseJewelTheme] with Swing compatibility mode enabled and the appropriate
 * platform bridge providers wired up.
 *
 * @param content The composable content to render under the bridged theme.
 */
@ApiStatus.Experimental
@ExperimentalJewelApi
@Composable
public fun SwingBridgeTheme(content: @Composable () -> Unit) {
    val themeData by bridgeThemeReader.currentBridgeThemeData.collectAsState()
    SwingBridgeTheme(themeData, content)
}

/**
 * [SwingBridgeTheme] with the snapshot [themeData] of the IDE theme. The density and the icon zoom take the IDE zoom of
 * the snapshot, so a change of the zoom alone recomposes them.
 */
@Composable
internal fun SwingBridgeTheme(themeData: BridgeThemeData, content: @Composable () -> Unit) {
    BaseJewelTheme(
        themeData.themeDefinition,
        ComponentStyling.with(themeData.componentStyling),
        swingCompatMode = true,
    ) {
        CompositionLocalProvider(
            LocalPainterHintsProvider provides
                remember(themeData.themeDefinition.isDark) {
                    BridgePainterHintsProvider(themeData.themeDefinition.isDark)
                },
            LocalNewUiChecker provides BridgeNewUiChecker,
            *ideScaleLocals(themeData.ideScale),
            LocalClipboard provides remember { JewelBridgeClipboard() },
            LocalMenuItemShortcutProvider provides BridgeMenuItemShortcutProvider,
            LocalMenuItemShortcutHintProvider provides BridgeMenuItemShortcutHintProvider,
            LocalTypography provides BridgeTypography,
            LocalUriHandler provides BridgeUriHandler,
            LocalMessageResourceResolverProvider provides remember { BridgeMessageResourceResolver() },
            LocalPlatformCursorController provides BridgePlatformCursorController,
            // the icons from icon descriptors follow the IDE theme, as the Swing icons around them do
            LocalForcedIconVariant provides null,
        ) {
            content()
        }
    }
}
