// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.bridge

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import org.jetbrains.jewel.ui.icon.LocalIconZoom
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * [ideScaleLocals] multiplies the density by the IDE zoom for `SwingBridgeTheme` and gives that zoom in
 * [LocalIconZoom]. An icon of the icon pipeline then takes the zoom out of the density, so a legacy Swing icon does not
 * get the zoom two times.
 */
public class IdeScaleLocalsTest {
    @JvmField @Rule public val rule: ComposeContentTestRule = createComposeRule()

    @Test
    public fun `the icon zoom is the IDE zoom that the density contains`() {
        var density = 0f
        var zoom = 0f
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2f)) {
                CompositionLocalProvider(*ideScaleLocals(1.5f)) {
                    density = LocalDensity.current.density
                    zoom = LocalIconZoom.current
                }
            }
        }
        rule.waitForIdle()

        assertEquals("the density with the IDE zoom", 3f, density, 0f)
        assertEquals("the IDE zoom", 1.5f, zoom, 0f)
        assertEquals("the density without the IDE zoom", 2f, density / zoom, 0f)
    }

    /** A nested bridge theme multiplies the density by the zoom again, so the icon zoom also contains both zooms. */
    @Test
    public fun `a nested IDE zoom multiplies the icon zoom`() {
        var density = 0f
        var zoom = 0f
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                CompositionLocalProvider(*ideScaleLocals(1.5f)) {
                    CompositionLocalProvider(*ideScaleLocals(2f)) {
                        density = LocalDensity.current.density
                        zoom = LocalIconZoom.current
                    }
                }
            }
        }
        rule.waitForIdle()

        assertEquals("the density with both zooms", 3f, density, 0f)
        assertEquals("both zooms", 3f, zoom, 0f)
    }
}
