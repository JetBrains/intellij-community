// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.ui.component

import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class BadgeUiTest {
    @Test
    fun `should render badge with text`() {
        runComposeUiTest {
            setContent { IntUiTheme { Badge { Text("New") } } }

            onNodeWithText("New").assertExists().assertIsDisplayed()
        }
    }

    @Test
    fun `should apply provided modifier correctly`() {
        runComposeUiTest {
            setContent { IntUiTheme { Badge(modifier = Modifier.testTag("badge-tag")) { Text("Beta") } } }

            onNodeWithText("Beta").assertExists()
            onNodeWithTag("badge-tag").assertExists()
        }
    }

    @Test
    fun `non-clickable badge should not have click action`() {
        runComposeUiTest {
            setContent { IntUiTheme { Badge(onClick = null) { Text("New") } } }

            onNodeWithText("New").assertHasNoClickAction()
        }
    }

    @Test
    fun `non-clickable badge should not have button role`() {
        runComposeUiTest {
            setContent { IntUiTheme { Badge(onClick = null) { Text("New") } } }

            val node = onNodeWithText("New")
            node.assertExists()

            val hasRole = node.fetchSemanticsNode().config.contains(SemanticsProperties.Role)
            assertFalse(hasRole, "Non-clickable badge should not have a button role")
        }
    }

    @Test
    fun `clickable badge should have click action`() {
        runComposeUiTest {
            setContent { IntUiTheme { Badge(onClick = {}) { Text("New") } } }

            onNodeWithText("New").assertHasClickAction()
        }
    }

    @Test
    fun `clickable badge should have button role`() {
        runComposeUiTest {
            setContent { IntUiTheme { Badge(onClick = {}) { Text("New") } } }

            onNodeWithText("New").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        }
    }

    @Test
    fun `clicking badge should trigger onClick`() {
        runComposeUiTest {
            var clicked = false
            setContent { IntUiTheme { Badge(onClick = { clicked = true }) { Text("New") } } }

            assertFalse(clicked, "Badge should not be clicked initially")

            onNodeWithText("New").performClick()
            waitForIdle()

            assertTrue(clicked, "Badge onClick should have been triggered")
        }
    }

    @Test
    fun `enabled badge should be enabled`() {
        runComposeUiTest {
            setContent { IntUiTheme { Badge(onClick = {}, enabled = true) { Text("New") } } }

            onNodeWithText("New").assertIsEnabled()
        }
    }

    @Test
    fun `disabled badge should not be enabled`() {
        runComposeUiTest {
            setContent { IntUiTheme { Badge(onClick = {}, enabled = false) { Text("New") } } }

            onNodeWithText("New").assertIsNotEnabled()
        }
    }

    @Test
    fun `disabled badge should not trigger onClick`() {
        runComposeUiTest {
            var clicked = false
            setContent { IntUiTheme { Badge(onClick = { clicked = true }, enabled = false) { Text("New") } } }

            onNodeWithText("New").performClick()
            waitForIdle()

            assertFalse(clicked, "Disabled badge should not trigger onClick")
        }
    }
}
