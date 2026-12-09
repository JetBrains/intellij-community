package org.jetbrains.jewel.bridge.actionSystem

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.coroutines.runBlocking
import org.jetbrains.jewel.foundation.actionSystem.provideData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
public class ProvideDataTest {
    @Test
    public fun `one component`() {
        runComposeUiTest {
            runBlocking {
                val sink = TestDataSink()
                val rootDataProviderModifier = RootDataProviderModifier()
                var focusManager: FocusManager? = null
                setContent {
                    focusManager = LocalFocusManager.current
                    Box(
                        modifier =
                            rootDataProviderModifier.testTag("provider").provideData { set("data", "ok") }.focusable()
                    )
                }
                awaitIdle()
                focusManager!!.moveFocus(FocusDirection.Next)
                awaitIdle()

                onNodeWithTag("provider").assertIsFocused()
                rootDataProviderModifier.uiDataSnapshot(sink)

                assertEquals("ok", sink.get("data"))
                assertNull(sink.get("another_data"))
            }
        }
    }

    @Test
    public fun `component hierarchy`() {
        runComposeUiTest {
            runBlocking {
                val rootDataProviderModifier = RootDataProviderModifier()
                var focusManager: FocusManager? = null
                setContent {
                    focusManager = LocalFocusManager.current
                    Box(
                        modifier =
                            rootDataProviderModifier
                                .testTag("root_provider")
                                .provideData {
                                    set("is_root", "yes")
                                    set("data", "notOk")
                                }
                                .focusable()
                    ) {
                        Box(modifier = Modifier.testTag("non_data_provider").focusable()) {
                            Box(
                                modifier =
                                    Modifier.testTag("data_provider_item")
                                        .provideData {
                                            set("data", "ok")
                                            set("one", "1")
                                        }
                                        .focusable()
                            )
                        }
                    }
                }

                awaitIdle()
                focusManager!!.moveFocus(FocusDirection.Next)
                awaitIdle()

                val sink = TestDataSink()
                onNodeWithTag("root_provider").assertIsFocused()
                rootDataProviderModifier.uiDataSnapshot(sink)
                assertEquals("yes", sink.get("is_root"))
                assertEquals("notOk", sink.get("data"))
                assertNull(sink.get("one"))

                focusManager.moveFocus(FocusDirection.Next)
                awaitIdle()
                sink.clear()

                onNodeWithTag("non_data_provider").assertIsFocused()
                rootDataProviderModifier.uiDataSnapshot(sink)
                // non_data_provider still should provide isRoot == true because it should be taken from
                // root
                // but shouldn't provide "one" yet
                assertEquals("yes", sink.get("is_root"))
                assertEquals("notOk", sink.get("data"))
                assertNull(sink.get("one"))

                focusManager.moveFocus(FocusDirection.Next)
                awaitIdle()
                sink.clear()

                onNodeWithTag("data_provider_item").assertIsFocused()
                rootDataProviderModifier.uiDataSnapshot(sink)
                assertEquals("yes", sink.get("is_root"))
                assertEquals("ok", sink.get("data"))
                assertEquals("1", sink.get("one"))
            }
        }
    }
}
