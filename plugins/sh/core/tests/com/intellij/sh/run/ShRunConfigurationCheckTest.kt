// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.execution.configurations.RuntimeConfigurationError
import com.intellij.sh.ShBundle
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

@TestApplication
internal class ShRunConfigurationCheckTest {
  companion object {
    private val projectFixture = projectFixture()
    private val workingDirectoryFixture = tempPathFixture()
  }

  @Test
  fun `a configuration with an empty command is not valid`() {
    assertThatThrownBy { createCommandConfiguration("").checkConfiguration() }
      .isInstanceOf(RuntimeConfigurationError::class.java)
      .hasMessage(ShBundle.message("sh.run.command.not.specified"))
  }

  @Test
  fun `a configuration with a blank command is not valid`() {
    assertThatThrownBy { createCommandConfiguration(" \t").checkConfiguration() }
      .isInstanceOf(RuntimeConfigurationError::class.java)
      .hasMessage(ShBundle.message("sh.run.command.not.specified"))
  }

  @Test
  fun `a configuration with a command is valid`() {
    assertThatCode { createCommandConfiguration("npm test").checkConfiguration() }
      .doesNotThrowAnyException()
  }

  /** Creates a configuration with the Command run kind, [command], and a working directory that exists. */
  private fun createCommandConfiguration(command: String): ShRunConfiguration {
    val factory = ShConfigurationType.getInstance().configurationFactories.single()
    return (factory.createTemplateConfiguration(projectFixture.get()) as ShRunConfiguration).apply {
      isExecuteScriptFile = false
      scriptText = command
      scriptWorkingDirectory = workingDirectoryFixture.get().toString()
    }
  }
}
