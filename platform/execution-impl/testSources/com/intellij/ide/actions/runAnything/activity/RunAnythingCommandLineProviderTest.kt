// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.ide.actions.runAnything.activity

import com.intellij.ide.actions.runAnything.activity.RunAnythingCommandLineProvider.CommandLine
import com.intellij.openapi.actionSystem.DataContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val HELP_COMMAND = "start"

class RunAnythingCommandLineProviderTest {
  private var helpCommand: String = HELP_COMMAND
  private var helpCommandAliases: List<String> = emptyList()

  @Test
  fun `test command line parsing`() {
    withCommandLineFor("start") {
      assertThat(it.parameters).isEmpty()
      assertThat(it.completedParameters).isEmpty()
      assertEquals("", it.command)
      assertEquals("", it.prefix)
      assertEquals("", it.toComplete)
    }
    withCommandLineFor("start task") {
      assertThat(it.parameters).containsExactly("task")
      assertThat(it.completedParameters).isEmpty()
      assertEquals("task", it.command)
      assertEquals("", it.prefix)
      assertEquals("task", it.toComplete)
    }
    withCommandLineFor("start task1 task2") {
      assertThat(it.parameters).containsExactly("task1", "task2")
      assertThat(it.completedParameters).containsExactly("task1")
      assertEquals("task1 task2", it.command)
      assertEquals("task1", it.prefix)
      assertEquals("task2", it.toComplete)
    }
    withCommandLineFor("start task1 task2 ") {
      assertThat(it.parameters).containsExactly("task1", "task2")
      assertThat(it.completedParameters).containsExactly("task1", "task2")
      assertEquals("task1 task2", it.command)
      assertEquals("task1 task2", it.prefix)
      assertEquals("", it.toComplete)
    }
    val doubleQuotedTask = "\"task with spaces\""
    withCommandLineFor("start task1 task2 $doubleQuotedTask") {
      assertThat(it.parameters).containsExactly("task1", "task2", doubleQuotedTask)
      assertThat(it.completedParameters).containsExactly("task1", "task2")
      assertEquals("task1 task2 $doubleQuotedTask", it.command)
      assertEquals("task1 task2", it.prefix)
      assertEquals(doubleQuotedTask, it.toComplete)
    }
    val incompleteDoubleQuotedTask = "\"incomplete 'task"
    withCommandLineFor("start task1 task2 $incompleteDoubleQuotedTask") {
      assertThat(it.parameters).containsExactly("task1", "task2", incompleteDoubleQuotedTask)
      assertThat(it.completedParameters).containsExactly("task1", "task2")
      assertEquals("task1 task2 $incompleteDoubleQuotedTask", it.command)
      assertEquals("task1 task2", it.prefix)
      assertEquals(incompleteDoubleQuotedTask, it.toComplete)
    }
    val superDoubleQuotedTask = "super\"complex task 'with \\\" escaped\"quote"
    withCommandLineFor("start task $superDoubleQuotedTask") {
      assertThat(it.parameters).containsExactly("task", superDoubleQuotedTask)
      assertThat(it.completedParameters).containsExactly("task")
      assertEquals("task $superDoubleQuotedTask", it.command)
      assertEquals("task", it.prefix)
      assertEquals(superDoubleQuotedTask, it.toComplete)
    }
    val singleQuotedTask = "'task with spaces'"
    withCommandLineFor("start task1 task2 $singleQuotedTask") {
      assertThat(it.parameters).containsExactly("task1", "task2", singleQuotedTask)
      assertThat(it.completedParameters).containsExactly("task1", "task2")
      assertEquals("task1 task2 $singleQuotedTask", it.command)
      assertEquals("task1 task2", it.prefix)
      assertEquals(singleQuotedTask, it.toComplete)
    }
    val incompleteSingleQuotedTask = "'incomplete \"task"
    withCommandLineFor("start task1 task2 $incompleteSingleQuotedTask") {
      assertThat(it.parameters).containsExactly("task1", "task2", incompleteSingleQuotedTask)
      assertThat(it.completedParameters).containsExactly("task1", "task2")
      assertEquals("task1 task2 $incompleteSingleQuotedTask", it.command)
      assertEquals("task1 task2", it.prefix)
      assertEquals(incompleteSingleQuotedTask, it.toComplete)
    }
    val superSingleQuotedTask = "super'complex task \"with \\' escaped'quote"
    withCommandLineFor("start task $superSingleQuotedTask") {
      assertThat(it.parameters).containsExactly("task", superSingleQuotedTask)
      assertThat(it.completedParameters).containsExactly("task")
      assertEquals("task $superSingleQuotedTask", it.command)
      assertEquals("task", it.prefix)
      assertEquals(superSingleQuotedTask, it.toComplete)
    }
  }

  @Test
  fun `test variants completion`() {
    assertThat(getValuesFor("task", "task1", "task2")).containsExactly("task1", "task2")
    assertThat(getValuesFor("task task", "task1", "task2")).containsExactly("task task1", "task task2")
    assertThat(getValuesFor("task 'incomplete task", "'task1'", "'task2'")).containsExactly("task 'task1'", "task 'task2'")
  }

  @Test
  fun `test help command aliases`() {
    withHelpCommands("start", "starts", "run") {
      assertThat(getValuesFor("task", "task1", "task2", prefix = "do")).isEmpty()
      assertThat(getValuesFor("task", "task1", "task2", prefix = "run")).containsExactly("task1", "task2")
      assertThat(getValuesFor("task", "task1", "task2", prefix = "runs")).isEmpty()
      assertThat(getValuesFor("task", "task1", "task2", prefix = "start")).containsExactly("task1", "task2")
      assertThat(getValuesFor("task", "task1", "task2", prefix = "starts")).containsExactly("task1", "task2")
    }
    withHelpCommands("start", "starts", "run") {
      withCommandLineFor("run task ") {
        assertThat(it.parameters).containsExactly("task")
        assertThat(it.completedParameters).containsExactly("task")
        assertEquals("run", it.helpCommand)
        assertEquals("task", it.command)
        assertEquals("task", it.prefix)
        assertEquals("", it.toComplete)
      }
      withCommandLineFor("start task ") {
        assertThat(it.parameters).containsExactly("task")
        assertThat(it.completedParameters).containsExactly("task")
        assertEquals("start", it.helpCommand)
        assertEquals("task", it.command)
        assertEquals("task", it.prefix)
        assertEquals("", it.toComplete)
      }
      withCommandLineFor("starts task ") {
        assertThat(it.parameters).containsExactly("task")
        assertThat(it.completedParameters).containsExactly("task")
        assertEquals("starts", it.helpCommand)
        assertEquals("task", it.command)
        assertEquals("task", it.prefix)
        assertEquals("", it.toComplete)
      }
    }
  }

  @Test
  fun `test recognition of command prefix`() {
    assertMatchingValue("", null)
    assertMatchingValue("s", null)
    assertMatchingValue("st", null)
    assertMatchingValue("start", "start")
    assertMatchingValue("start ", "start ")
    assertMatchingValue("start 123", "start 123")
    assertMatchingValue("start1", null)
    assertMatchingValue("starts", null)

    withCommandLineFor("") {
      assertEquals("start", it.helpCommand)
      assertEquals("", it.command)
    }
    withCommandLineFor("") {
      assertEquals("start", it.helpCommand)
      assertEquals("", it.command)
    }
    withCommandLineFor("s") {
      assertEquals("start", it.helpCommand)
      assertEquals("", it.command)
    }
    withCommandLineFor("st") {
      assertEquals("start", it.helpCommand)
      assertEquals("", it.command)
    }
    withCommandLineFor("start") {
      assertEquals("start", it.helpCommand)
      assertEquals("", it.command)
    }
    withCommandLineFor("start ") {
      assertEquals("start", it.helpCommand)
      assertEquals("", it.command)
    }
  }

  private fun withHelpCommands(helpCommand: String, vararg aliases: String, action: () -> Unit) {
    this.helpCommand = helpCommand
    helpCommandAliases = aliases.toList()
    try {
      action()
    }
    finally {
      this.helpCommand = HELP_COMMAND
      helpCommandAliases = emptyList()
    }
  }

  private fun getValuesFor(command: String, vararg variants: String, prefix: String = helpCommand): List<String> {
    val provider = object : RunAnythingCommandLineProvider() {
      override fun getHelpCommand() = this@RunAnythingCommandLineProviderTest.helpCommand

      override fun getHelpCommandAliases() = helpCommandAliases

      override fun suggestCompletionVariants(dataContext: DataContext, commandLine: CommandLine) =
        variants.asSequence()

      override fun run(dataContext: DataContext, commandLine: CommandLine) = true
    }
    val values = provider.getValues(DataContext.EMPTY_CONTEXT, "$prefix $command")
    assertTrue(values.all { it.startsWith("$prefix ") })
    return values.map { it.removePrefix("$prefix ") }
  }

  private fun withCommandLineFor(command: String, action: (CommandLine) -> Unit) {
    var isSuggestingTouched = false
    var isRunningTouched = false
    val provider = object : RunAnythingCommandLineProvider() {
      override fun getHelpCommand() = this@RunAnythingCommandLineProviderTest.helpCommand

      override fun getHelpCommandAliases() = helpCommandAliases

      override fun suggestCompletionVariants(dataContext: DataContext, commandLine: CommandLine): Sequence<String> {
        action(commandLine)
        isSuggestingTouched = true
        return emptySequence()
      }

      override fun run(dataContext: DataContext, commandLine: CommandLine): Boolean {
        action(commandLine)
        isRunningTouched = true
        return true
      }
    }
    provider.getValues(DataContext.EMPTY_CONTEXT, command)
    provider.execute(DataContext.EMPTY_CONTEXT, command)
    assertTrue(isSuggestingTouched)
    assertTrue(isRunningTouched)
  }

  private fun assertMatchingValue(commandLine: String, expected: String?) {
    val provider = object : RunAnythingCommandLineProvider() {
      override fun getHelpCommand() = this@RunAnythingCommandLineProviderTest.helpCommand

      override fun getHelpCommandAliases() = helpCommandAliases

      override fun suggestCompletionVariants(dataContext: DataContext, commandLine: CommandLine): Sequence<String> {
        return emptySequence()
      }

      override fun run(dataContext: DataContext, commandLine: CommandLine): Boolean {
        return true
      }
    }
    assertEquals(expected, provider.findMatchingValue(DataContext.EMPTY_CONTEXT, commandLine))
  }
}
