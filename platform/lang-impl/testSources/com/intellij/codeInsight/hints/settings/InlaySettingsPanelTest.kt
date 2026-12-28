// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hints.settings

import com.intellij.codeInsight.hints.ImmediateConfigurable
import com.intellij.codeInsight.hints.InlayGroup
import com.intellij.codeInsight.hints.InlayHintsSettings
import com.intellij.lang.Language
import com.intellij.openapi.Disposable
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.project.Project
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.ui.CheckedTreeNode
import com.intellij.util.ui.tree.TreeUtil
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.tree.DefaultMutableTreeNode

@TestApplication
internal class InlaySettingsPanelTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val project by projectFixture

  @TestDisposable
  private lateinit var disposable: Disposable

  private val language: Language = PlainTextLanguage.INSTANCE
  private var first = FakeModel("first", language)
  private val second = FakeModel("second", language)
  private var lastViewedProviderId: String? = null

  @BeforeEach
  fun setUp() {
    val provider = object : InlaySettingsProvider {
      override fun createModels(project: Project, language: Language): List<InlayProviderSettingsModel> = listOf(first, second)
      override fun getSupportedLanguages(project: Project): Collection<Language> = listOf(language)
    }
    ExtensionTestUtil.maskExtensions(InlaySettingsProvider.EP.EXTENSION_POINT_NAME, listOf(provider), disposable)
    ExtensionTestUtil.maskExtensions(InlayGroupSettingProvider.EP.EXTENSION_POINT_NAME, emptyList(), disposable)
    val settings = InlayHintsSettings.instance()
    lastViewedProviderId = settings.getLastViewedProviderId()
    assertThat(settings.hintsEnabledGlobally()).isTrue()
    assertThat(settings.hintsEnabled(language)).isTrue()
  }

  @AfterEach
  fun tearDown() {
    lastViewedProviderId?.let { InlayHintsSettings.instance().saveLastViewedProviderId(it) }
  }

  @Test
  fun `the language node is unchecked after reset when all its providers are disabled`() = runInEdtAndWait {
    first.stored = false
    second.stored = false
    val panel = InlaySettingsPanel(project)

    panel.reset()

    assertThat(panel.node(language).isChecked).isFalse()
    assertThat(panel.node(InlayGroup.OTHER_GROUP).isChecked).isFalse()
    assertThat(panel.isModified()).isFalse()
  }

  @Test
  fun `the language node is checked after reset when one of its providers is enabled`() = runInEdtAndWait {
    first.stored = true
    second.stored = false
    val panel = InlaySettingsPanel(project)

    panel.reset()

    assertThat(panel.node(language).isChecked).isTrue()
    assertThat(panel.node(InlayGroup.OTHER_GROUP).isChecked).isTrue()
    assertThat(panel.isModified()).isFalse()
  }

  @Test
  fun `clearing the last provider clears the language and group nodes`() = runInEdtAndWait {
    first.stored = true
    second.stored = true
    val panel = InlaySettingsPanel(project)
    panel.reset()

    panel.tree.setNodeState(panel.node(first), false)
    assertThat(panel.node(language).isChecked).isTrue()
    assertThat(panel.node(InlayGroup.OTHER_GROUP).isChecked).isTrue()

    panel.tree.setNodeState(panel.node(second), false)
    assertThat(panel.node(language).isChecked).isFalse()
    assertThat(panel.node(InlayGroup.OTHER_GROUP).isChecked).isFalse()
  }

  @Test
  fun `disabled providers stay unchecked after apply and reset`() = runInEdtAndWait {
    first.stored = true
    second.stored = true
    val panel = InlaySettingsPanel(project)
    panel.reset()
    panel.tree.setNodeState(panel.node(language), false)
    assertThat(panel.isModified()).isTrue()

    panel.apply()
    panel.reset()

    assertThat(first.stored).isFalse()
    assertThat(second.stored).isFalse()
    assertThat(InlayHintsSettings.instance().hintsEnabled(language)).isTrue()
    assertThat(panel.node(language).isChecked).isFalse()
    assertThat(panel.isModified()).isFalse()
  }

  @Test
  fun `options of a disabled provider keep their values after reset`() = runInEdtAndWait {
    val panel = panelWithDisabledProviderAndEnabledOptions()

    assertThat(first.cases.map { panel.node(it).isChecked }).containsExactly(false, false)
    assertThat(first.cases.map { it.value }).containsExactly(true, true)
    assertThat(panel.isModified()).isFalse()
  }

  @Test
  fun `apply of another change keeps the options of a disabled provider`() = runInEdtAndWait {
    val panel = panelWithDisabledProviderAndEnabledOptions()
    panel.tree.setNodeState(panel.node(second), false)

    panel.apply()

    assertThat(second.stored).isFalse()
    assertThat(first.stored).isFalse()
    assertThat(first.storedOptions).containsExactly(true, true)
    assertThat(panel.isModified()).isFalse()
  }

  @Test
  fun `checking one option of a disabled provider leaves the other option off`() = runInEdtAndWait {
    val panel = panelWithDisabledProviderAndEnabledOptions()

    panel.tree.setNodeState(panel.node(first.cases[0]), true)

    assertThat(panel.node(first).isChecked).isTrue()
    assertThat(panel.node(first.cases[1]).isChecked).isFalse()
    assertThat(first.cases.map { it.value }).containsExactly(true, false)

    panel.apply()
    panel.reset()

    assertThat(first.stored).isTrue()
    assertThat(first.storedOptions).containsExactly(true, false)
    assertThat(first.cases.map { panel.node(it).isChecked }).containsExactly(true, false)
    assertThat(panel.isModified()).isFalse()
  }

  @Test
  fun `checking a disabled provider checks all its options`() = runInEdtAndWait {
    val panel = panelWithDisabledProviderAndEnabledOptions()

    panel.tree.setNodeState(panel.node(first), true)
    panel.apply()

    assertThat(first.stored).isTrue()
    assertThat(first.storedOptions).containsExactly(true, true)
    assertThat(first.cases.map { panel.node(it).isChecked }).containsExactly(true, true)
    assertThat(panel.isModified()).isFalse()
  }

  /** The state of a provider that is off by default and has options that are on by default, as `kotlin.lambdas.hints`. */
  private fun panelWithDisabledProviderAndEnabledOptions(): InlaySettingsPanel {
    first = FakeModel("first", language, optionCount = 2)
    first.stored = false
    second.stored = true
    val panel = InlaySettingsPanel(project)
    panel.reset()
    return panel
  }

  private fun InlaySettingsPanel.node(userObject: Any): CheckedTreeNode =
    TreeUtil.findNode(tree.model.root as DefaultMutableTreeNode) { it.userObject == userObject } as CheckedTreeNode

  private class FakeModel(id: String, language: Language, optionCount: Int = 0) : InlayProviderSettingsModel(true, id, language) {
    var stored: Boolean = true
    val storedOptions: MutableList<Boolean> = MutableList(optionCount) { true }
    private val options: MutableList<Boolean> = MutableList(optionCount) { true }

    override val name: String = id
    override val component: JComponent = JPanel()
    override val description: String? = null
    override val previewText: String? = null
    @Deprecated("Not used in new UI")
    override val mainCheckBoxLabel: String = id
    override val cases: List<ImmediateConfigurable.Case> = List(optionCount) { index ->
      ImmediateConfigurable.Case("option $index", "$id.option$index", { options[index] }, { options[index] = it })
    }

    override fun getCasePreview(case: ImmediateConfigurable.Case?): String? = null
    override fun getCasePreviewLanguage(case: ImmediateConfigurable.Case?): Language? = null
    override fun getCaseDescription(case: ImmediateConfigurable.Case): String? = null

    override fun apply() {
      stored = isEnabled
      options.forEachIndexed { index, value -> storedOptions[index] = value }
    }

    override fun isModified(): Boolean = isEnabled != stored || options != storedOptions

    override fun reset() {
      isEnabled = stored
      storedOptions.forEachIndexed { index, value -> options[index] = value }
    }
  }
}
