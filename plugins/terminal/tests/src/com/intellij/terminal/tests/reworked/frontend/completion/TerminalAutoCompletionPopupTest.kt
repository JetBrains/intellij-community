package com.intellij.terminal.tests.reworked.frontend.completion

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.utils.io.deleteRecursively
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.block.completion.TerminalCommandCompletionShowingMode
import org.jetbrains.plugins.terminal.block.completion.TerminalCommandCompletionShowingMode.ALWAYS
import org.jetbrains.plugins.terminal.block.completion.TerminalCommandCompletionShowingMode.ONLY_PARAMETERS
import org.jetbrains.plugins.terminal.block.completion.spec.ShellCommandSpec
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.createTempDirectory

@TestApplication
internal class TerminalAutoCompletionPopupTest {
  private val project get() = projectFixture.get()

  @TestDisposable
  private lateinit var testRootDisposable: Disposable

  val testCommandSpec = ShellCommandSpec("test_cmd") {
    subcommands {
      subcommand("start") {
        option("--long-opt1")
        option("--long-opt2")
      }
      subcommand("status") {
        argument {
          suggestions("server", "server-db")
        }
      }
      subcommand("stop") {
        option("-a")
        option("-A")
        option("-l")
      }
    }

    option("--some-opt")
    option("--some-other-opt")

    argument {
      suggestions("arg1", "arg2")
    }
  }

  @Test
  fun `test completion popup shows automatically on typing subcommand name (mode always)`() {
    assertPopupShowsAutomatically(ALWAYS, initialText = "test_cmd s", typed = "t", "start", "status", "stop")
  }

  @Test
  fun `test completion popup shows automatically on typing option name (mode always)`() {
    assertPopupShowsAutomatically(ALWAYS, initialText = "test_cmd start --lon", typed = "g", "--long-opt1", "--long-opt2")
  }

  @Test
  fun `test completion popup shows automatically on typing argument name (mode always)`() {
    assertPopupShowsAutomatically(ALWAYS, initialText = "test_cmd status se", typed = "r", "server", "server-db")
  }

  @Test
  fun `test completion popup doesn't show automatically in context with subcommand suggestions (mode only parameters)`() {
    assertPopupDoesNotShowAutomatically(ONLY_PARAMETERS, initialText = "test_cmd s", typed = "t")
  }

  @Test
  fun `test completion popup shows automatically on typing option name (mode only parameters)`() {
    assertPopupShowsAutomatically(ONLY_PARAMETERS, initialText = "test_cmd start --lon", typed = "g", "--long-opt1", "--long-opt2")
  }

  @Test
  fun `test completion popup shows automatically on typing argument name (mode only parameters)`() {
    assertPopupShowsAutomatically(ONLY_PARAMETERS, initialText = "test_cmd status se", typed = "r", "server", "server-db")
  }

  @Test
  fun `test completion popup doesn't show option suggestions automatically on typing '-'`() {
    assertPopupDoesNotShowAutomatically(ONLY_PARAMETERS, initialText = "test_cmd stop ", typed = "-")
  }

  @Test
  fun `test completion popup doesn't show automatically on typing short option`() {
    assertPopupDoesNotShowAutomatically(ONLY_PARAMETERS, initialText = "test_cmd stop -", typed = "a")
  }

  private fun assertPopupShowsAutomatically(
    mode: TerminalCommandCompletionShowingMode,
    initialText: String,
    typed: String,
    vararg expectedItems: String,
  ) {
    doTest(mode, initialText) { fixture ->
      fixture.type(typed)
      fixture.awaitNewCompletionPopupOpened()
      fixture.assertActiveLookupItems(*expectedItems)
    }
  }

  private fun assertPopupDoesNotShowAutomatically(mode: TerminalCommandCompletionShowingMode, initialText: String, typed: String) {
    doTest(mode, initialText) { fixture ->
      fixture.type(typed)
      fixture.awaitPendingRequestsProcessed()
      assertThat(fixture.isLookupActive()).isFalse()
    }
  }

  private fun doTest(
    mode: TerminalCommandCompletionShowingMode,
    initialText: String = "",
    block: suspend (TerminalCompletionFixture) -> Unit,
  ) = timeoutRunBlocking(context = Dispatchers.EDT) {
    doWithEchoingCompletionFixture(project, testCommandSpec, createTempDir()) { fixture ->
      fixture.awaitShellIntegrationFeaturesInitialized()

      fixture.typeWithNoCompletion(initialText)

      fixture.setCompletionOptions(
        showPopupAutomatically = true,
        showingMode = mode,
        parentDisposable = testRootDisposable
      )

      block(fixture)
    }
  }

  private fun createTempDir(): Path {
    return createTempDirectory().also {
      Disposer.register(testRootDisposable) { it.deleteRecursively() }
    }
  }

  private suspend fun TerminalCompletionFixture.typeWithNoCompletion(text: String) {
    val disposable = Disposer.newDisposable(testRootDisposable)
    disableAutoCompletionPopup(disposable)
    try {
      type(text)
    }
    finally {
      Disposer.dispose(disposable)
    }
  }

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }
}