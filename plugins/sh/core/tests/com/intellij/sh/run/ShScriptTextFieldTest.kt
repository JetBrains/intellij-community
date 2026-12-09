// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.execution.RunManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import javax.swing.JTextField

private const val MULTILINE_COMMAND = "cd build\nmake"

@TestApplication
internal class ShScriptTextFieldTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val project get() = projectFixture.get()

  @Test
  fun `an unchanged field gives the text with its line breaks`() {
    val field = JTextField()
    val scriptText = ShScriptTextField(field)

    scriptText.text = MULTILINE_COMMAND

    assertThat(field.text).isEqualTo("cd build make")
    assertThat(scriptText.text).isEqualTo(MULTILINE_COMMAND)
  }

  @Test
  fun `an edited field gives the edited text`() {
    val field = JTextField()
    val scriptText = ShScriptTextField(field)
    scriptText.text = MULTILINE_COMMAND

    field.text = "make all"

    assertThat(scriptText.text).isEqualTo("make all")
  }

  @Test
  fun `the new editor keeps a command of several lines`(): Unit = timeoutRunBlocking {
    assertThat(roundTrip { ShRunConfigurationNewEditor(project) }).isEqualTo(MULTILINE_COMMAND)
  }

  @Test
  fun `the old editor keeps a command of several lines`(): Unit = timeoutRunBlocking {
    assertThat(roundTrip { ShRunConfigurationEditor(project) }).isEqualTo(MULTILINE_COMMAND)
  }

  /** Resets a new editor from a command of several lines, applies it to a new configuration, and returns the script text. */
  private suspend fun roundTrip(createEditor: () -> SettingsEditor<ShRunConfiguration>): String =
    withContext(Dispatchers.EDT) {
      val source = createConfiguration().apply {
        isExecuteScriptFile = false
        scriptText = MULTILINE_COMMAND
      }
      val target = createConfiguration()
      val editor = createEditor()
      try {
        editor.resetFrom(source)
        editor.applyTo(target)
      }
      finally {
        Disposer.dispose(editor)
      }
      target.scriptText
    }

  private fun createConfiguration(): ShRunConfiguration =
    RunManager.getInstance(project).createConfiguration("test", ShConfigurationType.getInstance()).configuration as ShRunConfiguration
}
