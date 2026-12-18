// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.execution.RunManager
import com.intellij.execution.configuration.EnvironmentVariablesData
import com.intellij.openapi.util.JDOMUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.assertj.core.api.Assertions.assertThat
import org.jdom.Element
import org.junit.jupiter.api.Test

private const val SCRIPT_TEXT_SHELL_TAG = "SCRIPT_TEXT_SHELL"
private const val MARKDOWN_CODE_BLOCK_TAG = "MARKDOWN_CODE_BLOCK"

@TestApplication
internal class ShRunConfigurationExternalizationTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  @Test
  fun `the shell of the script text survives a save`() {
    val configuration = createConfiguration()
    configuration.scriptTextShell = "zsh"

    val element = Element("configuration")
    configuration.writeExternal(element)
    val loaded = createConfiguration()
    loaded.readExternal(element)

    assertThat(loaded.scriptTextShell).isEqualTo("zsh")
  }

  @Test
  fun `the mark of a Markdown code block survives a save`() {
    val configuration = createConfiguration()
    configuration.isMarkdownCodeBlock = true

    val element = Element("configuration")
    configuration.writeExternal(element)
    val loaded = createConfiguration()
    loaded.readExternal(element)

    assertThat(loaded.isMarkdownCodeBlock).isTrue()
  }

  @Test
  fun `a configuration without a shell and a mark writes neither`() {
    val element = Element("configuration")
    createConfiguration().writeExternal(element)

    assertThat(element.children.mapNotNull { it.getAttributeValue("name") })
      .doesNotContain(SCRIPT_TEXT_SHELL_TAG, MARKDOWN_CODE_BLOCK_TAG)
    val loaded = createConfiguration()
    loaded.readExternal(element)
    assertThat(loaded.scriptTextShell).isEmpty()
    assertThat(loaded.isMarkdownCodeBlock).isFalse()
  }

  @Test
  fun `a file of the former hand-written format loads`() {
    val element = JDOMUtil.load("""
      <configuration name="hello" type="ShConfigurationType">
        <option name="SCRIPT_TEXT" value="echo hello" />
        <option name="INDEPENDENT_SCRIPT_PATH" value="true" />
        <option name="SCRIPT_PATH" value="/home/user/hello.sh" />
        <option name="SCRIPT_OPTIONS" value="-x" />
        <option name="INDEPENDENT_SCRIPT_WORKING_DIRECTORY" value="true" />
        <option name="SCRIPT_WORKING_DIRECTORY" value="/home/user" />
        <option name="INDEPENDENT_INTERPRETER_PATH" value="true" />
        <option name="INTERPRETER_PATH" value="/bin/bash" />
        <option name="INTERPRETER_OPTIONS" value="-e" />
        <option name="INTERPRETER_FROM_FILE" value="true" />
        <option name="EXECUTE_IN_TERMINAL" value="false" />
        <option name="EXECUTE_SCRIPT_FILE" value="true" />
        <option name="SCRIPT_TEXT_SHELL" value="zsh" />
        <option name="MARKDOWN_CODE_BLOCK" value="true" />
        <envs pass-parent-envs="false">
          <env name="FOO" value="BAR" />
        </envs>
      </configuration>
      """.trimIndent())

    val loaded = createConfiguration()
    loaded.readExternal(element)

    assertThat(loaded.scriptText).isEqualTo("echo hello")
    assertThat(loaded.scriptPath).isEqualTo("/home/user/hello.sh")
    assertThat(loaded.scriptOptions).isEqualTo("-x")
    assertThat(loaded.scriptWorkingDirectory).isEqualTo("/home/user")
    assertThat(loaded.interpreterPath).isEqualTo("/bin/bash")
    assertThat(loaded.interpreterOptions).isEqualTo("-e")
    assertThat(loaded.isExecuteInTerminal).isFalse()
    assertThat(loaded.isExecuteScriptFile).isTrue()
    assertThat(loaded.scriptTextShell).isEqualTo("zsh")
    assertThat(loaded.isMarkdownCodeBlock).isTrue()
    assertThat(loaded.envData.envs).isEqualTo(mapOf("FOO" to "BAR"))
    assertThat(loaded.envData.isPassParentEnvs).isFalse()
  }

  @Test
  fun `a save keeps the option names of the former format`() {
    val configuration = createConfiguration()
    configuration.setScriptPath("/home/user/hello.sh")
    configuration.setExecuteInTerminal(false)
    configuration.setEnvData(EnvironmentVariablesData.create(mapOf("FOO" to "BAR"), false))

    val element = Element("configuration")
    configuration.writeExternal(element)

    val options = element.getChildren("option").associate { it.getAttributeValue("name") to it.getAttributeValue("value") }
    assertThat(options["INDEPENDENT_SCRIPT_PATH"]).isEqualTo("true")
    assertThat(options["SCRIPT_PATH"]).isEqualTo("/home/user/hello.sh")
    assertThat(options["EXECUTE_IN_TERMINAL"]).isEqualTo("false")
    val envs = element.getChild("envs")
    assertThat(envs).isNotNull()
    assertThat(envs.getAttributeValue("pass-parent-envs")).isEqualTo("false")
    assertThat(envs.getChildren("env").single().getAttributeValue("name")).isEqualTo("FOO")
    assertThat(envs.getChildren("env").single().getAttributeValue("value")).isEqualTo("BAR")
  }

  @Test
  fun `each setter bumps the modification count of the options`() {
    val options = ShRunConfigurationOptions()
    var count = options.modificationCount

    fun assertBumped() {
      assertThat(options.modificationCount).isGreaterThan(count)
      count = options.modificationCount
    }

    options.scriptText = "echo hello"
    assertBumped()
    options.executeInTerminal = false
    assertBumped()
    options.envs.passParentEnvs = false
    assertBumped()
    options.envs.envs = mutableListOf(ShEnvironmentVariable("FOO", "BAR"))
    assertBumped()
  }

  private fun createConfiguration(): ShRunConfiguration {
    val settings = RunManager.getInstance(projectFixture.get()).createConfiguration("", ShConfigurationType.getInstance())
    return settings.configuration as ShRunConfiguration
  }
}
