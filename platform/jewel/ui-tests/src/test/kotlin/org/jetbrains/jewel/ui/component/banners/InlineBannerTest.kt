package org.jetbrains.jewel.ui.component.banners

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme
import org.jetbrains.jewel.ui.component.InlineInformationBanner
import org.jetbrains.jewel.ui.component.banner.BannerIconActionScope
import org.jetbrains.jewel.ui.component.banner.BannerLinkActionScope
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class InlineBannerTest : SharedBannerTest() {
    @Test
    fun `when the incoming width is unbounded, wrap the content`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    Box(Modifier.horizontalScroll(rememberScrollState())) {
                        InlineInformationBanner(
                            text = "Lipsum.",
                            linkActions = { action("Action") {} },
                            iconActions = {
                                iconAction(AllIconsKeys.General.Gear, "Settings") {}
                                iconAction(AllIconsKeys.Actions.Close, "Close") {}
                            },
                        )
                    }
                }
            }

            onNodeWithText("Lipsum.").assertIsDisplayed()
            onNodeWithText("Action").assertIsDisplayed()
            onNodeWithContentDescription("Settings").assertIsDisplayed()
            onNodeWithContentDescription("Close").assertIsDisplayed()

            val bounds = onNodeWithTag("InlineBanner").getBoundsInRoot()
            assertTrue(bounds.right - bounds.left > 0.dp, "The banner collapsed to a zero width")
        }
    }

    @Test
    fun `when the banner is taller than its content, keep the link actions inside it`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    InlineInformationBanner(
                        text = "Lipsum.",
                        linkActions = { action("Action") {} },
                        modifier = Modifier.width(720.dp).height(120.dp),
                    )
                }
            }

            val bannerBounds = onNodeWithTag("InlineBanner").getBoundsInRoot()
            val textBounds = onNodeWithText("Lipsum.").getBoundsInRoot()
            val linkBounds = onNodeWithText("Action").getBoundsInRoot()

            assertTrue(
                linkBounds.bottom <= bannerBounds.bottom,
                "The link actions were pushed outside the banner (${linkBounds.bottom} > ${bannerBounds.bottom})",
            )
            assertTrue(
                linkBounds.top - textBounds.bottom < 16.dp,
                "The link actions were not placed right below the text (gap of ${linkBounds.top - textBounds.bottom})",
            )
        }
    }

    @Test
    fun `when there are action icons, the title and content must not extend under them`() {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    InlineInformationBanner(
                        title = "A title",
                        iconActions = {
                            iconAction(AllIconsKeys.General.Gear, "Settings") {}
                            iconAction(AllIconsKeys.Actions.Close, "Close") {}
                        },
                        modifier = Modifier.width(720.dp),
                    ) {
                        Box(Modifier.fillMaxWidth().height(16.dp).testTag("bannerTextArea"))
                    }
                }
            }

            val textArea = onNodeWithTag("bannerTextArea").getBoundsInRoot()
            val leftmostIcon = onNodeWithContentDescription("Settings").getBoundsInRoot()

            assertTrue(
                textArea.right <= leftmostIcon.left,
                "The text area runs under the action icons " +
                    "(it ends at ${textArea.right}, the icons start at ${leftmostIcon.left})",
            )
        }
    }

    override fun runBannerTest(
        text: String,
        linkActions: (BannerLinkActionScope.() -> Unit)?,
        iconActions: (BannerIconActionScope.() -> Unit)?,
        block: ComposeUiTest.() -> Unit,
    ) {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    InlineInformationBanner(
                        text = text,
                        linkActions = linkActions,
                        iconActions = iconActions,
                        modifier = Modifier.width(720.dp),
                    )
                }
            }
            block()
        }
    }
}
