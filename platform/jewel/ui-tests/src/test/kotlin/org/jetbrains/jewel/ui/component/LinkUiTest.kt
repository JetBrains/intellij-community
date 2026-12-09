package org.jetbrains.jewel.ui.component

import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class LinkUiTest {
    @Test
    fun `should apply provided modifier correctly`() {
        runComposeUiTest {
            setContent { IntUiTheme { Link("Whatever", {}, modifier = Modifier.testTag("123banana")) } }
            onNodeWithText("Whatever").assertExists()
            onNodeWithTag("123banana").assertExists()
        }
    }
}
