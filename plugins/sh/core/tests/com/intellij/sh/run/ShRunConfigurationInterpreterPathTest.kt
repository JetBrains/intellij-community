// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.execution.RunManager
import com.intellij.execution.configurations.RuntimeConfigurationError
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import java.nio.file.Files
import java.nio.file.Path

private val CONTAINER = object : EelDescriptor {
  override val name: String = "container"
  override val osFamily: EelOsFamily = EelOsFamily.Posix
}

@TestApplication
internal class ShRunConfigurationInterpreterPathTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val tempDir by tempPathFixture()

  @Test
  fun `a shebang interpreter is a path of the target environment, not of the host`() {
    val path = configuration("/opt/custom/bin/bash").getInterpreterEelPath(CONTAINER)

    assertThat(path).isNotNull()
    assertThat(path!!.descriptor).isEqualTo(CONTAINER)
    assertThat(path.toString()).isEqualTo("/opt/custom/bin/bash")
  }

  @Test
  fun `a host path of the local environment stays a local path`() {
    val interpreter = tempDir.resolve("bash").toString()

    val path = configuration(interpreter).getInterpreterEelPath(LocalEelDescriptor)

    assertThat(path).isNotNull()
    assertThat(path!!.descriptor).isEqualTo(LocalEelDescriptor)
    assertThat(path.toString()).isEqualTo(interpreter)
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `a Windows host executable passes validation for a POSIX target`() {
    val interpreter = Path.of(System.getProperty("java.home"), "bin", "java.exe")

    configuration(interpreter.toString()).checkInterpreterConfiguration(CONTAINER)
  }

  @Test
  fun `a plain interpreter name is no path of the environment`() {
    assertThat(configuration("bash").getInterpreterEelPath(CONTAINER)).isNull()
    assertThat(configuration("bash").getInterpreterEelPath(LocalEelDescriptor)).isNull()
  }

  @Test
  fun `a command name passes the check of a run in the terminal`() {
    scriptFileConfiguration("zsh", executeInTerminal = true).checkConfiguration()
    scriptFileConfiguration("powershell.exe", executeInTerminal = true).checkConfiguration()
  }

  @Test
  fun `a command name fails the check of a run outside the terminal`() {
    assertThatThrownBy { scriptFileConfiguration("zsh", executeInTerminal = false).checkConfiguration() }
      .isInstanceOf(RuntimeConfigurationError::class.java)
  }

  /** A configuration of an existing script file in [tempDir]. */
  private fun scriptFileConfiguration(interpreterPath: String, executeInTerminal: Boolean): ShRunConfiguration {
    val script = Files.writeString(tempDir.resolve("run.sh"), "echo 1\n")
    return configuration(interpreterPath).apply {
      isExecuteScriptFile = true
      isExecuteInTerminal = executeInTerminal
      scriptPath = script.toString()
      scriptWorkingDirectory = tempDir.toString()
    }
  }

  private fun configuration(interpreterPath: String): ShRunConfiguration {
    val settings = RunManager.getInstance(projectFixture.get()).createConfiguration("test", ShConfigurationType.getInstance())
    return (settings.configuration as ShRunConfiguration).apply { this.interpreterPath = interpreterPath }
  }
}
