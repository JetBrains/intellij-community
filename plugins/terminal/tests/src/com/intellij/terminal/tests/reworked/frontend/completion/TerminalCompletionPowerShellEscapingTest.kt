package com.intellij.terminal.tests.reworked.frontend.completion

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import org.jetbrains.plugins.terminal.block.completion.spec.ShellCommandSpec
import org.jetbrains.plugins.terminal.block.completion.spec.ShellCompletionSuggestion
import org.junit.jupiter.api.Test

@TestApplication
internal class TerminalCompletionPowerShellEscapingTest {
  private val project get() = projectFixture.get()

  @TestDisposable
  private lateinit var testRootDisposable: Disposable

  @Test
  fun `item is surrounded with single quotes`() {
    doTest { fixture ->
      fixture.mockSuggestions(
        prefixReplacementIndex = 0,
        "with spaces",
        "dummy"
      )
      fixture.type("test_cmd ")
      fixture.callCompletionPopup()
      fixture.insertCompletionItem("with spaces")
      fixture.assertCommandTextState("test_cmd 'with spaces<cursor>'")
    }
  }

  @Test
  fun `whole token is surrounded with single quotes`() {
    doTest { fixture ->
      fixture.mockSuggestions(
        prefixReplacementIndex = 3,
        "with spaces",
        "dummy"
      )
      fixture.type("test_cmd C:/")
      fixture.callCompletionPopup()
      fixture.insertCompletionItem("with spaces")
      fixture.assertCommandTextState("test_cmd 'C:/with spaces<cursor>'")
    }
  }

  @Test
  fun `suggestion is inserted as is if there is a starting quote`() {
    doTest { fixture ->
      fixture.mockSuggestions(
        prefixReplacementIndex = 3,
        "with spaces",
        "dummy"
      )
      fixture.type("test_cmd 'C:/")
      fixture.callCompletionPopup()
      fixture.insertCompletionItem("with spaces")
      fixture.assertCommandTextState("test_cmd 'C:/with spaces<cursor>")
    }
  }

  @Test
  fun `closing quote is not duplicated when starting with no quote`() {
    doTest { fixture ->
      fixture.mockSuggestions(
        prefixReplacementIndex = 3,
        "with spaces",
        "dummy"
      )
    fixture.type("test_cmd C:/'")
      fixture.pressLeft()
      fixture.callCompletionPopup()
      fixture.insertCompletionItem("with spaces")
      fixture.assertCommandTextState("test_cmd 'C:/with spaces<cursor>'")
    }
  }

  @Test
  fun `closing quote is not duplicated when starting with quote`() {
    doTest { fixture ->
      fixture.mockSuggestions(
        prefixReplacementIndex = 3,
        "with spaces",
        "dummy"
      )
    fixture.type("test_cmd 'C:/'")
      fixture.pressLeft()
      fixture.callCompletionPopup()
      fixture.insertCompletionItem("with spaces")
      fixture.assertCommandTextState("test_cmd 'C:/with spaces<cursor>'")
    }
  }

  @Test
  fun `single quotes inside suggestion are escaped`() {
    doTest { fixture ->
      fixture.mockSuggestions(
        prefixReplacementIndex = 0,
        "it's a test",
        "dummy"
      )
      fixture.type("test_cmd ")
      fixture.callCompletionPopup()
      fixture.insertCompletionItem("it's a test")
      fixture.assertCommandTextState("test_cmd 'it''s a test<cursor>'")
    }
  }

  private fun doTest(block: suspend (TerminalCompletionFixture) -> Unit) = timeoutRunBlocking(context = Dispatchers.EDT) {
    doWithManualCompletionFixtureInUserHome(project, testRootDisposable, shellCommand = listOf("powershell.exe"), block = block)
  }

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }
}

internal fun TerminalCompletionFixture.mockSuggestions(
  prefixReplacementIndex: Int,
  vararg toSuggest: String,
) {
  val spec = ShellCommandSpec("test_cmd") {
    argument {
      suggestions {
        toSuggest.map {
          ShellCompletionSuggestion(it) {
            prefixReplacementIndex(prefixReplacementIndex)
          }
        }
      }
    }
  }

  mockTestShellCommand(spec)
}
