// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.block.completion

import com.intellij.terminal.completion.spec.ShellCommandResult
import com.intellij.terminal.completion.spec.ShellCompletionSuggestion
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.intellij.lang.annotations.Language
import org.jetbrains.plugins.terminal.TerminalEngine
import org.jetbrains.plugins.terminal.block.completion.spec.specs.make.ShellMakeCommandSpec
import org.jetbrains.plugins.terminal.testFramework.completion.ShellCompletionTestFixture
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.provider.MethodSource

@Language("makefile")
private const val MAKEFILE: String = """
foo: ## Foo comment
${"\t"}@run foo > /dev/null

bar: foo
${"\t"}@run bar > /dev/null

MODULE ?= "foo" # Just a variable

xyz: bar nonexistent ######    Xyz comment 
${"\t"}@run xyz > /dev/null

# PHONY should be ignored
.PHONY: foo bar nonexistent

# Commented out target should be ignored
#ignored: foo bar ## Ignored comment

"""

private const val INVALID_MAKEFILE: String = """
This is an incorrect Makefile
"""

@TestApplication
@ParameterizedClass(name = "{0}")
@MethodSource("engine")
class ShellMakefileCompletionTest(private val engine: TerminalEngine) {
  private val project get() = projectFixture.get()

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)

    @JvmStatic
    fun engine(): List<TerminalEngine> = listOf(TerminalEngine.REWORKED, TerminalEngine.NEW_TERMINAL)
  }

  private val commandName = "make"

  private val spec = ShellMakeCommandSpec.create()

  @Test
  fun `complete make`() {
    val suggestions = getMakefileSuggestions(MAKEFILE)
    val actual = suggestions.map { it.name to it.description }
    assertThat(actual).containsExactlyInAnyOrderElementsOf(listOf(
      "foo" to "Foo comment",
      "bar" to "Dependencies: foo",
      "xyz" to "Xyz comment\nDependencies: bar nonexistent",
    ))
  }

  @Test
  fun `try complete on incorrect makefile`() {
    val suggestions = getMakefileSuggestions(INVALID_MAKEFILE)
    assertThat(suggestions).isNullOrEmpty()
  }

  private fun getMakefileSuggestions(makefile: String): List<ShellCompletionSuggestion> {
    val fixture = ShellCompletionTestFixture.builder(project)
      .setIsReworkedTerminal(engine == TerminalEngine.REWORKED)
      .mockCommandSpecs(spec)
      .mockShellCommandResults { command ->
        if (command.startsWith("command cat ") || command.startsWith("cat ")) {
          ShellCommandResult.create(makefile, 0)
        }
        else {
          throw UnsupportedOperationException("Unsupported test command: $command")
        }
      }
      .build()

    return runBlocking {
      fixture.getCompletions("$commandName ")
    }
  }
}
