// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.codeInsight.hints

import com.intellij.codeInsight.hints.presentation.SpacePresentation
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.runInEdtAndWait
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class InlayHintsPassFactoryInternalTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  @TestDisposable
  lateinit var testRootDisposable: Disposable

  @Test
  fun testDumbMode(): Unit = timeoutRunBlocking {
    myFixture.configureByText("file.txt", "text")
    val language = PlainTextLanguage.INSTANCE
    ExtensionTestUtil.maskExtensions(InlayHintsProviderFactory.EP, listOf(object : InlayHintsProviderFactory {
      override fun getProvidersInfo(): List<ProviderInfo<out Any>> {
        val smart = ProviderInfo(language, DummyProvider(SettingsKey("smart.key"), object : InlayHintsCollector {
          override fun collect(element: PsiElement, editor: Editor, sink: InlayHintsSink): Boolean {
            if (DumbService.isDumb(element.project)) throw IndexNotReadyException.create()
            else sink.addInlineElement(1, true, SpacePresentation(1, 1), false)
            return false
          }
        }))
        val dumbAware = ProviderInfo(language, object : DummyProvider(SettingsKey("dumb.aware.key"), object : InlayHintsCollector {
          override fun collect(element: PsiElement, editor: Editor, sink: InlayHintsSink): Boolean {
            sink.addInlineElement(0, true, SpacePresentation(1, 1), false)
            return false
          }
        }), DumbAware {})
        return listOf(
          dumbAware,
          smart,
        )
      }
    }), testRootDisposable)

    CodeInsightTestFixtureImpl.mustWaitForSmartMode(false, testRootDisposable)
    DumbModeTestUtils.runInDumbModeSynchronously(myFixture.project) {
      myFixture.doHighlighting()
      runInEdtAndWait {
        assertEquals(1, myFixture.editor.inlayModel.getInlineElementsInRange(0, 1).size)
      }
      CodeInsightTestFixtureImpl.mustWaitForSmartMode(true, testRootDisposable)
    }

    myFixture.doHighlighting()
    withContext(Dispatchers.EDT) {
      assertEquals(2, myFixture.editor.inlayModel.getInlineElementsInRange(0, 1).size)
    }
  }

  private open class DummyProvider(override val key: SettingsKey<NoSettings>, val collector: InlayHintsCollector): InlayHintsProvider<NoSettings> {
    override fun getCollectorFor(file: PsiFile, editor: Editor, settings: NoSettings, sink: InlayHintsSink): InlayHintsCollector {
      return collector
    }

    override fun createSettings(): NoSettings = NoSettings()

    override val name: String
      get() = throw NotImplementedError()
    override val previewText: String
      get() = throw NotImplementedError()

    override fun createConfigurable(settings: NoSettings): ImmediateConfigurable = throw NotImplementedError()
  }
}
