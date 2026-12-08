package org.jetbrains.jewel.ui.component.banners

import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme
import org.jetbrains.jewel.ui.component.DefaultInformationBanner
import org.jetbrains.jewel.ui.component.banner.BannerIconActionScope
import org.jetbrains.jewel.ui.component.banner.BannerLinkActionScope

@OptIn(ExperimentalTestApi::class)
class DefaultBannerTest : SharedBannerTest() {
    override fun runBannerTest(
        text: String,
        linkActions: (BannerLinkActionScope.() -> Unit)?,
        iconActions: (BannerIconActionScope.() -> Unit)?,
        block: ComposeUiTest.() -> Unit,
    ) {
        runComposeUiTest {
            setContent {
                IntUiTheme {
                    DefaultInformationBanner(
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
