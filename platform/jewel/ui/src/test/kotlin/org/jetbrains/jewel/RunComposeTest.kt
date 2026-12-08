package org.jetbrains.jewel

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest

/** Runs [block] in a Compose UI test that shows [composable]. */
@OptIn(ExperimentalTestApi::class)
internal fun runComposeTest(composable: @Composable () -> Unit, block: suspend ComposeUiTest.() -> Unit) {
    runComposeUiTest {
        setContent(composable)
        block()
    }
}
