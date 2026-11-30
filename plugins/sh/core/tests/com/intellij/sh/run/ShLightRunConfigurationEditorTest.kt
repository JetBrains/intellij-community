// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.execution.RunManager
import com.intellij.execution.configuration.EnvironmentVariablesData
import com.intellij.execution.impl.RunnerAndConfigurationSettingsImpl
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.application.EDT
import com.intellij.openapi.util.Disposer
import com.intellij.sh.ShBundle
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
internal class ShLightRunConfigurationEditorTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val project get() = projectFixture.get()

  @Test
  fun `the editor gives the configuration the values that it shows`(): Unit = timeoutRunBlocking {
    val source = createSettings()
    source.shConfiguration.apply {
      isExecuteScriptFile = true
      scriptPath = "/work/run.sh"
      interpreterOptions = "-x"
      scriptOptions = "--fast"
      scriptWorkingDirectory = "/work"
      envData = EnvironmentVariablesData.create(mapOf("MODE" to "test"), false)
      isExecuteInTerminal = false
      isAllowRunningInParallel = true
    }
    source.isActivateToolWindowBeforeRun = false
    source.isFocusToolWindowBeforeRun = true
    source.isEditBeforeRun = true
    val target = createSettings()

    withEditor { editor ->
      reset(editor, source)
      apply(editor, target)
    }

    val configuration = target.shConfiguration
    assertThat(configuration.isExecuteScriptFile).isTrue()
    assertThat(configuration.scriptPath).isEqualTo("/work/run.sh")
    assertThat(configuration.interpreterOptions).isEqualTo("-x")
    assertThat(configuration.scriptOptions).isEqualTo("--fast")
    assertThat(configuration.scriptWorkingDirectory).isEqualTo("/work")
    assertThat(configuration.envData).isEqualTo(EnvironmentVariablesData.create(mapOf("MODE" to "test"), false))
    assertThat(configuration.isExecuteInTerminal).isFalse()
    assertThat(configuration.isAllowRunningInParallel).isTrue()
    assertThat(target.isActivateToolWindowBeforeRun).isFalse()
    assertThat(target.isFocusToolWindowBeforeRun).isTrue()
    assertThat(target.isEditBeforeRun).isTrue()
  }

  @Test
  fun `an option that the popup removes gives its default value to the configuration`(): Unit = timeoutRunBlocking {
    val source = createSettings()
    source.shConfiguration.apply {
      isExecuteScriptFile = true
      scriptPath = "/work/run.sh"
      interpreterOptions = "-x"
      scriptOptions = "--fast"
      envData = EnvironmentVariablesData.create(mapOf("MODE" to "test"), true)
    }
    val target = createSettings()

    withEditor { editor ->
      reset(editor, source)
      for (key in listOf("sh.run.light.option.interpreter.options",
                         "sh.run.light.option.arguments",
                         "sh.run.light.option.environment.variables")) {
        removeOption(editor, ShBundle.message(key))
      }
      apply(editor, target)
    }

    val configuration = target.shConfiguration
    assertThat(configuration.interpreterOptions).isEmpty()
    assertThat(configuration.scriptOptions).isEmpty()
    assertThat(configuration.envData).isEqualTo(EnvironmentVariablesData.DEFAULT)
    assertThat(configuration.scriptPath).isEqualTo("/work/run.sh")
  }

  @Test
  fun `a command keeps the interpreter options and the arguments of the script`(): Unit = timeoutRunBlocking {
    val source = createSettings()
    source.shConfiguration.apply {
      isExecuteScriptFile = false
      scriptText = "echo test"
      interpreterOptions = "-x"
      scriptOptions = "--fast"
    }
    val target = createSettings()

    withEditor { editor ->
      reset(editor, source)
      apply(editor, target)
    }

    val configuration = target.shConfiguration
    assertThat(configuration.isExecuteScriptFile).isFalse()
    assertThat(configuration.scriptText).isEqualTo("echo test")
    assertThat(configuration.interpreterOptions).isEqualTo("-x")
    assertThat(configuration.scriptOptions).isEqualTo("--fast")
  }

  private fun createSettings(): RunnerAndConfigurationSettingsImpl {
    val factory = ShConfigurationType.getInstance().configurationFactories.single()
    return RunManager.getInstance(project).createConfiguration("test", factory) as RunnerAndConfigurationSettingsImpl
  }

  /** Runs [action] on the EDT with a new editor, and disposes the editor after it. The editor is a Swing component. */
  private suspend fun withEditor(action: (ShLightRunConfigurationEditor) -> Unit) {
    withContext(Dispatchers.EDT) {
      val editor = ShLightRunConfigurationEditor(project)
      try {
        action(editor)
      }
      finally {
        Disposer.dispose(editor)
      }
    }
  }

  /** Resets [editor] in the order of the platform: the run settings first, and then the configuration. */
  private fun reset(editor: ShLightRunConfigurationEditor, settings: RunnerAndConfigurationSettingsImpl) {
    editor.resetEditorFrom(settings)
    editor.resetFrom(settings.shConfiguration)
  }

  private fun apply(editor: ShLightRunConfigurationEditor, settings: RunnerAndConfigurationSettingsImpl) {
    editor.applyEditorTo(settings)
    editor.applyTo(settings.shConfiguration)
  }

  /** Clears the item with [text] in the "Modify options" popup of [editor]. */
  private fun removeOption(editor: ShLightRunConfigurationEditor, text: String) {
    val action = editor.createModifyOptionsGroup().childActionsOrStubs
      .filterIsInstance<ToggleAction>()
      .single { it.templateText == text }
    val event = TestActionEvent.createTestEvent(action)
    assertThat(action.isSelected(event)).describedAs(text).isTrue()
    action.setSelected(event, false)
  }

  private val RunnerAndConfigurationSettingsImpl.shConfiguration: ShRunConfiguration
    get() = configuration as ShRunConfiguration
}
