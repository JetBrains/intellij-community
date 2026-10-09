// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compose.ide.plugin.codeInsight.completion

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionContributorEP
import com.intellij.codeInsight.lookup.LookupElementPresentation
import com.intellij.compose.ide.plugin.codeInsight.CARET
import com.intellij.compose.ide.plugin.codeInsight.configureByText
import com.intellij.compose.ide.plugin.codeInsight.enableComposeInTest
import com.intellij.compose.ide.plugin.shared.icons.ComposeIdePluginSharedIcons
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.extensions.LoadingOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.jetbrains.kotlin.idea.test.KotlinLightCodeInsightFixtureTestCase
import javax.swing.Icon

internal class ComposableFunctionCompletionContributorTest : KotlinLightCodeInsightFixtureTestCase() {

  override fun setUp() {
    super.setUp()
    val contributor = CompletionContributorEP(
      "kotlin",
      ComposableFunctionCompletionContributor::class.java.name,
      DefaultPluginDescriptor("testComposableFunctionCompletion"),
    )
    CompletionContributor.EP.point.registerExtension(
      contributor,
      LoadingOrder.readOrder("first, before KotlinCompletionContributor"),
      testRootDisposable,
    )
    myFixture.enableComposeInTest()
    myFixture.addFileToProject(
      "com/example/MyViews.kt",
      """
        package com.example

        import androidx.compose.runtime.Composable

        @Composable
        fun FoobarComposable() {}

        fun FoobarNotComposable() {}

        object FoobarObject {
          @Composable
          fun FoobarMember() {}

          fun FoobarMemberNotComposable() {}
        }
      """.trimIndent(),
    )
  }

  fun testComposableFunctionIcon() {
    myFixture.configureByText(
      """
        package com.example

        fun test() {
          Foobar$CARET
        }
      """.trimIndent(),
    )

    myFixture.completeBasic()

    val icons = renderedIcons()
    icons.getValue("FoobarComposable") shouldBe ComposeIdePluginSharedIcons.ComposableFunction
    icons.getValue("FoobarNotComposable") shouldNotBe ComposeIdePluginSharedIcons.ComposableFunction
  }

  fun testComposableMemberFunctionIcon() {
    myFixture.configureByText(
      """
        package com.example

        fun test() {
          FoobarObject.Foobar$CARET
        }
      """.trimIndent(),
    )

    myFixture.completeBasic()

    val icons = renderedIcons()
    icons.getValue("FoobarMember") shouldBe ComposeIdePluginSharedIcons.ComposableFunction
    icons.getValue("FoobarMemberNotComposable") shouldNotBe ComposeIdePluginSharedIcons.ComposableFunction
  }

  private fun renderedIcons(): Map<String, Icon?> = runReadActionBlocking {
    myFixture.lookupElements.orEmpty().associate { element ->
      val presentation = LookupElementPresentation()
      element.renderElement(presentation)
      element.lookupString to presentation.icon
    }
  }
}
