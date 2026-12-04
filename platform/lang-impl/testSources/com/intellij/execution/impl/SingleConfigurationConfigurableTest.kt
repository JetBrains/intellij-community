// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.impl

import com.intellij.execution.Executor
import com.intellij.execution.RunManager
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.ConfigurationType
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.configurations.RunConfigurationBase
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.ui.RunnerAndConfigurationAwareSettingsEditor
import com.intellij.openapi.application.EDT
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.ui.EmptyIcon
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import javax.swing.Icon
import javax.swing.JCheckBox
import javax.swing.JComponent

@TestApplication
internal class SingleConfigurationConfigurableTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val project get() = projectFixture.get()

  @Test
  fun `a snapshot keeps the parallel run flag that the editor of the run settings shows`(): Unit = timeoutRunBlocking {
    val settings = RunManager.getInstance(project).createConfiguration("test", ParallelRunConfigurationType.factory)

    val isAllowRunningInParallel = withContext(Dispatchers.EDT) {
      val configurable = SingleConfigurationConfigurable.editSettings<RunConfiguration>(settings, null)
      try {
        val component = configurable.createComponent()
        checkNotNull(UIUtil.findComponentOfType(component, ParallelRunCheckBox::class.java)) { "No check box of the editor" }
          .isSelected = true
        configurable.createSnapshot(true).configuration.isAllowRunningInParallel
      }
      finally {
        configurable.disposeUIResources()
      }
    }

    assertThat(isAllowRunningInParallel).isTrue()
  }
}

private object ParallelRunConfigurationType : ConfigurationType {
  val factory: ConfigurationFactory = object : ConfigurationFactory(this) {
    override fun createTemplateConfiguration(project: Project): RunConfiguration = ParallelRunConfiguration(project, this)

    override fun getId(): String = "SingleConfigurationConfigurableTestFactory"
  }

  override fun getDisplayName(): String = "Parallel Run"

  override fun getConfigurationTypeDescription(): String = "Parallel Run"

  override fun getIcon(): Icon = EmptyIcon.ICON_16

  override fun getId(): String = "SingleConfigurationConfigurableTestType"

  override fun getConfigurationFactories(): Array<ConfigurationFactory> = arrayOf(factory)
}

private class ParallelRunConfiguration(project: Project, factory: ConfigurationFactory) : RunConfigurationBase<Any>(project, factory, "") {
  override fun getConfigurationEditor(): SettingsEditor<out RunConfiguration> = ParallelRunEditor()

  override fun getState(executor: Executor, environment: ExecutionEnvironment): RunProfileState? = null
}

/** Edits the parallel run flag of the configuration, as the "Allow multiple instances" tag of a fragmented editor does. */
private class ParallelRunEditor : SettingsEditor<ParallelRunConfiguration>(), RunnerAndConfigurationAwareSettingsEditor {
  private val checkBox = ParallelRunCheckBox()

  override fun resetEditorFrom(s: ParallelRunConfiguration) {
    checkBox.isSelected = s.isAllowRunningInParallel
  }

  override fun applyEditorTo(s: ParallelRunConfiguration) {
    s.isAllowRunningInParallel = checkBox.isSelected
  }

  override fun createEditor(): JComponent = checkBox

  override fun resetEditorFrom(s: RunnerAndConfigurationSettingsImpl): Unit = Unit

  override fun applyEditorTo(s: RunnerAndConfigurationSettingsImpl): Unit = Unit

  override fun targetChanged(targetName: String?): Unit = Unit

  override fun isInplaceValidationSupported(): Boolean = false
}

private class ParallelRunCheckBox : JCheckBox()
