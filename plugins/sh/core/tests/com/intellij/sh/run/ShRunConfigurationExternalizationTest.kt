// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.execution.RunManager
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.assertj.core.api.Assertions.assertThat
import org.jdom.Element
import org.junit.jupiter.api.Test

private const val SCRIPT_TEXT_SHELL_TAG = "SCRIPT_TEXT_SHELL"
private const val MARKDOWN_CODE_BLOCK_TAG = "MARKDOWN_CODE_BLOCK"
private const val INTERPRETER_FROM_FILE_TAG = "INTERPRETER_FROM_FILE"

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
  fun `the mark of an interpreter from the file survives a save`() {
    val configuration = createConfiguration()
    configuration.setInterpreterFromFile("/bin/bash", "-e")

    val element = Element("configuration")
    configuration.writeExternal(element)
    val loaded = createConfiguration()
    loaded.readExternal(element)

    assertThat(loaded.isInterpreterFromFile).isTrue()
    assertThat(loaded.interpreterPath).isEqualTo("/bin/bash")
    assertThat(loaded.interpreterOptions).isEqualTo("-e")
  }

  @Test
  fun `a configuration without a shell and a mark writes neither`() {
    val element = Element("configuration")
    createConfiguration().writeExternal(element)

    assertThat(element.children.mapNotNull { it.getAttributeValue("name") })
      .doesNotContain(SCRIPT_TEXT_SHELL_TAG, MARKDOWN_CODE_BLOCK_TAG, INTERPRETER_FROM_FILE_TAG)
    val loaded = createConfiguration()
    loaded.readExternal(element)
    assertThat(loaded.scriptTextShell).isEmpty()
    assertThat(loaded.isMarkdownCodeBlock).isFalse()
    assertThat(loaded.isInterpreterFromFile).isFalse()
  }

  private fun createConfiguration(): ShRunConfiguration {
    val settings = RunManager.getInstance(projectFixture.get()).createConfiguration("", ShConfigurationType.getInstance())
    return settings.configuration as ShRunConfiguration
  }
}
