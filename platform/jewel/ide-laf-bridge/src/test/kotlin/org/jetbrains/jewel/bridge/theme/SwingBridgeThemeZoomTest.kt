// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.bridge.theme

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import com.intellij.testFramework.ApplicationRule
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.jewel.bridge.SwingBridgeReader.BridgeThemeData
import org.jetbrains.jewel.ui.icon.LocalIconZoom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test

/**
 * The IDE zoom is a part of the snapshot of the theme. A change of the zoom alone gives a new snapshot, and
 * [SwingBridgeTheme] applies the zoom of the snapshot to the density and to [LocalIconZoom].
 */
public class SwingBridgeThemeZoomTest {
    @JvmField @Rule public val applicationRule: ApplicationRule = ApplicationRule()

    @JvmField @Rule public val rule: ComposeContentTestRule = createComposeRule()

    @Test
    public fun `a change of the IDE zoom alone gives the theme a new density and icon zoom`() {
        val atZoom1 = BridgeThemeData.DEFAULT.copy(ideScale = 1f)
        val atZoom2 = BridgeThemeData.DEFAULT.copy(ideScale = 2f)
        // a state flow drops a snapshot that is equal to the current one
        assertNotEquals("the snapshots at two zooms", atZoom1, atZoom2)

        val themeData = MutableStateFlow(atZoom1)
        var density = 0f
        var zoom = 0f
        rule.setContent {
            val data by themeData.collectAsState()
            CompositionLocalProvider(LocalDensity provides Density(2f)) {
                SwingBridgeTheme(data) {
                    density = LocalDensity.current.density
                    zoom = LocalIconZoom.current
                }
            }
        }
        rule.waitForIdle()
        assertEquals("the density at the zoom 1", 2f, density, 0f)
        assertEquals("the icon zoom at the zoom 1", 1f, zoom, 0f)

        rule.runOnIdle { themeData.value = atZoom2 }
        rule.waitForIdle()

        assertEquals("the density at the zoom 2", 4f, density, 0f)
        assertEquals("the icon zoom at the zoom 2", 2f, zoom, 0f)
    }
}
