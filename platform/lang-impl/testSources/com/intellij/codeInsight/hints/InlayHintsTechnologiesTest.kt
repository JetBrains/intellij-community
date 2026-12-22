// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hints

import com.intellij.codeInsight.daemon.impl.ParameterHintsPresentationManager
import com.intellij.codeInsight.hints.declarative.HintFormat
import com.intellij.codeInsight.hints.declarative.InlayTreeSink
import com.intellij.codeInsight.hints.declarative.InlineInlayPosition
import com.intellij.codeInsight.hints.declarative.SharedBypassCollector
import com.intellij.codeInsight.hints.declarative.impl.DeclarativeHintsSettingsProvider
import com.intellij.codeInsight.hints.declarative.impl.inlineDeclarativeHintInlays
import com.intellij.codeInsight.hints.presentation.PresentationFactory
import com.intellij.codeInsight.hints.settings.InlaySettingsProvider
import com.intellij.codeInsight.hints.settings.language.ParameterInlayProviderSettingsModel
import com.intellij.codeInsight.hints.settings.providers.NewInlaySettingsProvider
import com.intellij.codeInsight.hints.settings.providers.ParameterInlaySettingsProvider
import com.intellij.lang.LanguageExtensionPoint
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.extensions.TechnologyFilter
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiPlainText
import com.intellij.testFramework.FakeTechnologyFilter
import com.intellij.testFramework.IndexingTestUtil.Companion.suspendUntilIndexesAreReady
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.installTechnologyFilter
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.editorFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.publishTechnologyChange
import com.intellij.util.ArrayUtilRt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import javax.swing.JPanel
import kotlin.time.Duration.Companion.seconds
import com.intellij.codeInsight.hints.declarative.InlayHintsCollector as DeclarativeInlayHintsCollector
import com.intellij.codeInsight.hints.declarative.InlayHintsProvider as DeclarativeInlayHintsProvider
import com.intellij.codeInsight.hints.declarative.InlayHintsProviderExtensionBean as DeclarativeInlayHintsProviderExtensionBean
import com.intellij.codeInsight.hints.declarative.InlayHintsProviderFactory as DeclarativeInlayHintsProviderFactory

/** The inlay passes run the inlay providers that apply to the project of the file, see [TechnologyFilter]. */
@TestApplication
internal class InlayHintsTechnologiesTest {
  companion object {
    private val projectFixture = projectFixture()
    private val project by projectFixture
    private val psiFileFixture = projectFixture.moduleFixture().sourceRootFixture().psiFileFixture("test.txt", "some text")
    private val psiFile by psiFileFixture
  }

  private val editor by psiFileFixture.editorFixture()

  private val providerModule = DefaultPluginDescriptor(PluginId.getId("technology.inlays"), javaClass.classLoader)

  @Test
  fun `the declarative pass skips a provider of a module that does not apply to the project`(@TestDisposable disposable: Disposable) {
    timeoutRunBlocking(60.seconds) {
      val bean = DeclarativeInlayHintsProviderExtensionBean()
      bean.implementationClass = MarkingDeclarativeProvider::class.java.name
      bean.language = PlainTextLanguage.INSTANCE.id
      bean.group = InlayGroup.OTHER_GROUP
      bean.providerId = DECLARATIVE_PROVIDER_ID
      bean.bundle = "messages.LangBundle"
      bean.nameKey = "inlay.rename.link.label.more.options"
      bean.pluginDescriptor = providerModule
      DeclarativeInlayHintsProviderExtensionBean.EP.point.registerExtension(bean, providerModule, disposable)
      val filter = installFilter(disposable)

      assertThat(highlightAndGetHints { editor.inlineDeclarativeHintInlays.size }).isEqualTo(1)
      assertThat(settingsModelIds(DeclarativeHintsSettingsProvider())).contains(DECLARATIVE_PROVIDER_ID)
      assertThat(DeclarativeHintsSettingsProvider().getSupportedLanguages(project)).contains(PlainTextLanguage.INSTANCE)

      filter.changeApplicable(false)
      assertThat(highlightAndGetHints { editor.inlineDeclarativeHintInlays.size }).isEqualTo(0)
      assertThat(DeclarativeInlayHintsProviderFactory.getProviderInfo(PlainTextLanguage.INSTANCE, DECLARATIVE_PROVIDER_ID, project)).isNull()
      assertThat(settingsModelIds(DeclarativeHintsSettingsProvider())).doesNotContain(DECLARATIVE_PROVIDER_ID)
      assertThat(DeclarativeHintsSettingsProvider().getSupportedLanguages(project)).doesNotContain(PlainTextLanguage.INSTANCE)

      filter.changeApplicable(true)
      assertThat(highlightAndGetHints { editor.inlineDeclarativeHintInlays.size }).isEqualTo(1)
      assertThat(DeclarativeInlayHintsProviderFactory.getProviderInfo(PlainTextLanguage.INSTANCE, DECLARATIVE_PROVIDER_ID, project)).isNotNull()
    }
  }

  @Test
  fun `the inlay pass skips a provider of a module that does not apply to the project`(@TestDisposable disposable: Disposable) {
    timeoutRunBlocking(60.seconds) {
      val bean = InlayHintsProviderExtensionBean()
      bean.implementationClass = MarkingProvider::class.java.name
      bean.language = PlainTextLanguage.INSTANCE.id
      bean.settingsKeyId = MARKING_PROVIDER_KEY.id
      bean.pluginDescriptor = providerModule
      InlayHintsProviderExtension.inlayProviderName.point.registerExtension(bean, providerModule, disposable)
      val filter = installFilter(disposable)

      assertThat(highlightAndGetHints { markingHints() }).isEqualTo(1)
      assertThat(settingsModelIds(NewInlaySettingsProvider())).contains(MARKING_PROVIDER_KEY.id)
      assertThat(NewInlaySettingsProvider().getSupportedLanguages(project)).contains(PlainTextLanguage.INSTANCE)

      filter.changeApplicable(false)
      assertThat(highlightAndGetHints { markingHints() }).isEqualTo(0)
      assertThat(settingsModelIds(NewInlaySettingsProvider())).doesNotContain(MARKING_PROVIDER_KEY.id)
      assertThat(NewInlaySettingsProvider().getSupportedLanguages(project)).doesNotContain(PlainTextLanguage.INSTANCE)

      filter.changeApplicable(true)
      assertThat(highlightAndGetHints { markingHints() }).isEqualTo(1)
    }
  }

  @Test
  fun `the parameter hints pass skips a provider of a module that does not apply to the project`(@TestDisposable disposable: Disposable) {
    timeoutRunBlocking(60.seconds) {
      val bean = LanguageExtensionPoint<InlayParameterHintsProvider>(PlainTextLanguage.INSTANCE.id, MarkingParameterHintsProvider())
      bean.pluginDescriptor = providerModule
      PARAMETER_NAME_HINTS_EP.point.registerExtension(bean, providerModule, disposable)
      val filter = installFilter(disposable)

      highlight()
      assertThat(parameterHints()).isEqualTo(1)
      assertThat(settingsModelIds(ParameterInlaySettingsProvider())).containsExactly(ParameterInlayProviderSettingsModel.ID)
      assertThat(ParameterInlaySettingsProvider().getSupportedLanguages(project)).contains(PlainTextLanguage.INSTANCE)

      filter.changeApplicable(false)
      highlight()
      assertThat(parameterHints()).isEqualTo(0)
      assertThat(InlayParameterHintsExtension.forLanguage(PlainTextLanguage.INSTANCE, project)).isNull()
      assertThat(settingsModelIds(ParameterInlaySettingsProvider())).isEmpty()
      assertThat(ParameterInlaySettingsProvider().getSupportedLanguages(project)).doesNotContain(PlainTextLanguage.INSTANCE)

      filter.changeApplicable(true)
      highlight()
      assertThat(parameterHints()).isEqualTo(1)
    }
  }

  private fun installFilter(disposable: Disposable): FakeTechnologyFilter = installTechnologyFilter(FakeTechnologyFilter(), disposable)

  /** Changes the answer for the provider module in the project, and publishes the change as the product does. */
  private suspend fun FakeTechnologyFilter.changeApplicable(value: Boolean) {
    setApplicable(providerModule, value, project)
    publishTechnologyChange(project)
  }

  /** The ids of the models that the settings page shows for plain text in the project. */
  private fun settingsModelIds(settingsProvider: InlaySettingsProvider): List<String> {
    return settingsProvider.createModels(project, PlainTextLanguage.INSTANCE).map { it.id }
  }

  private fun markingHints(): Int {
    return editor.inlayModel.getInlineElementsInRange(0, editor.document.textLength).count { it.renderer is InlineInlayRenderer }
  }

  /** The parameter hints after the end of the hint animation, which removes a deleted hint. */
  private suspend fun parameterHints(): Int {
    val manager = ParameterHintsPresentationManager.getInstance()
    return withContext(Dispatchers.EDT) {
      while (manager.isAnimationInProgress(editor)) {
        delay(10)
      }
      manager.getParameterHintsInRange(editor, 0, editor.document.textLength).size
    }
  }

  private suspend fun highlightAndGetHints(hints: () -> Int): Int {
    highlight()
    return withContext(Dispatchers.EDT) { hints() }
  }

  private suspend fun highlight() {
    suspendUntilIndexesAreReady(project)
    CodeInsightTestFixtureImpl.instantiateAndRun(psiFile, editor, ArrayUtilRt.EMPTY_INT_ARRAY, false, false)
  }

}

private const val DECLARATIVE_PROVIDER_ID = "technology.declarative"

private val MARKING_PROVIDER_KEY = SettingsKey<NoSettings>("technology.inlays")

/** Adds a declarative hint at the start of a file. The extension point creates the instance by reflection. */
private class MarkingDeclarativeProvider : DeclarativeInlayHintsProvider {
  override fun createCollector(file: PsiFile, editor: Editor): DeclarativeInlayHintsCollector {
    return object : SharedBypassCollector {
      override fun collectFromElement(element: PsiElement, sink: InlayTreeSink) {
        if (element is PsiFile) {
          sink.addPresentation(InlineInlayPosition(0, false), hintFormat = HintFormat.default) { text("declarative") }
        }
      }
    }
  }
}

/** Adds a hint at the start of a file. The extension point creates the instance by reflection. */
@Suppress("UnstableApiUsage")
private class MarkingProvider : InlayHintsProvider<NoSettings> {
  override val key: SettingsKey<NoSettings> = MARKING_PROVIDER_KEY
  override val name: String = "Marking"
  override val previewText: String? = null

  override fun createSettings(): NoSettings = NoSettings()

  override fun createConfigurable(settings: NoSettings): ImmediateConfigurable {
    return object : ImmediateConfigurable {
      override fun createComponent(listener: ChangeListener) = JPanel()
    }
  }

  override fun getCollectorFor(file: PsiFile, editor: Editor, settings: NoSettings, sink: InlayHintsSink): InlayHintsCollector? {
    return object : FactoryInlayHintsCollector(editor) {
      override fun collect(element: PsiElement, editor: Editor, sink: InlayHintsSink): Boolean {
        if (element is PsiFile) {
          sink.addInlineElement(0, false, PresentationFactory(editor).smallText("marking"), false)
        }
        return true
      }
    }
  }
}

/** Adds a parameter hint inside the text of a plain text file. */
private class MarkingParameterHintsProvider : InlayParameterHintsProvider {
  override fun getParameterHints(element: PsiElement): List<InlayInfo> {
    return if (element is PsiPlainText) listOf(InlayInfo("marking", 5, false, false, false)) else emptyList()
  }

  override fun getDefaultBlackList(): Set<String> = emptySet()
}
