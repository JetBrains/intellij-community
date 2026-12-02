package com.intellij.terminal.tests.reworked.frontend.completion

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.util.Disposer
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.tests.reworked.frontend.completion.TerminalCompletionFixture.Companion.doWithCompletionFixture
import com.intellij.terminal.tests.reworked.util.EchoingTerminalSession
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.utils.io.deleteRecursively
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.block.completion.TerminalCommandCompletionShowingMode
import org.jetbrains.plugins.terminal.block.completion.spec.ShellCommandSpec
import org.jetbrains.plugins.terminal.session.impl.TerminalStartupOptionsImpl
import org.jetbrains.plugins.terminal.startup.TerminalProcessType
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
    doTest(TerminalCommandCompletionShowingMode.ALWAYS, initialText = "test_cmd s") { fixture ->
      fixture.type("t")
      fixture.awaitNewCompletionPopupOpened()

      val lookup = fixture.getActiveLookup() ?: error("No active lookup")
      assertThat(lookup.items.map { it.lookupString })
        .hasSameElementsAs(listOf("start", "status", "stop"))
    }
  }

  @Test
  fun `test completion popup shows automatically on typing option name (mode always)`() {
    doTest(TerminalCommandCompletionShowingMode.ALWAYS, initialText = "test_cmd start --lon") { fixture ->
      fixture.type("g")
      fixture.awaitNewCompletionPopupOpened()

      val lookup = fixture.getActiveLookup() ?: error("No active lookup")
      assertThat(lookup.items.map { it.lookupString })
        .hasSameElementsAs(listOf("--long-opt1", "--long-opt2"))
    }
  }

  @Test
  fun `test completion popup shows automatically on typing argument name (mode always)`() {
    doTest(TerminalCommandCompletionShowingMode.ALWAYS, initialText = "test_cmd status se") { fixture ->
      fixture.type("r")
      fixture.awaitNewCompletionPopupOpened()

      val lookup = fixture.getActiveLookup() ?: error("No active lookup")
      assertThat(lookup.items.map { it.lookupString })
        .hasSameElementsAs(listOf("server", "server-db"))
    }
  }

  @Test
  fun `test completion popup doesn't show automatically in context with subcommand suggestions (mode only parameters)`() {
    doTest(TerminalCommandCompletionShowingMode.ONLY_PARAMETERS, initialText = "test_cmd s") { fixture ->
      fixture.type("t")
      fixture.awaitPendingRequestsProcessed()
      assertThat(fixture.isLookupActive()).isFalse()
    }
  }

  @Test
  fun `test completion popup shows automatically on typing option name (mode only parameters)`() {
    doTest(TerminalCommandCompletionShowingMode.ALWAYS, initialText = "test_cmd start --lon") { fixture ->
      fixture.type("g")
      fixture.awaitNewCompletionPopupOpened()

      val lookup = fixture.getActiveLookup() ?: error("No active lookup")
      assertThat(lookup.items.map { it.lookupString })
        .hasSameElementsAs(listOf("--long-opt1", "--long-opt2"))
    }
  }

  @Test
  fun `test completion popup shows automatically on typing argument name (mode only parameters)`() {
    doTest(TerminalCommandCompletionShowingMode.ONLY_PARAMETERS, initialText = "test_cmd status se") { fixture ->
      fixture.type("r")
      fixture.awaitNewCompletionPopupOpened()

      val lookup = fixture.getActiveLookup() ?: error("No active lookup")
      assertThat(lookup.items.map { it.lookupString })
        .hasSameElementsAs(listOf("server", "server-db"))
    }
  }

  @Test
  fun `test completion popup doesn't show option suggestions automatically on typing '-'`() {
    doTest(TerminalCommandCompletionShowingMode.ONLY_PARAMETERS, initialText = "test_cmd stop ") { fixture ->
      fixture.type("-")
      fixture.awaitPendingRequestsProcessed()
      assertThat(fixture.isLookupActive()).isFalse()
    }
  }

  @Test
  fun `test completion popup doesn't show automatically on typing short option`() {
    doTest(TerminalCommandCompletionShowingMode.ONLY_PARAMETERS, initialText = "test_cmd stop -") { fixture ->
      fixture.type("a")
      fixture.awaitPendingRequestsProcessed()
      assertThat(fixture.isLookupActive()).isFalse()
    }
  }

  private fun doTest(
    mode: TerminalCommandCompletionShowingMode,
    initialText: String = "",
    block: suspend (TerminalCompletionFixture) -> Unit,
  ) = timeoutRunBlocking(context = Dispatchers.EDT) {
      val fixtureScope = childScope("TerminalCompletionFixture")
      val startupOptions = TerminalStartupOptionsImpl(
        shellCommand = listOf("/bin/zsh", "--login", "-i"),
        workingDirectory = createTempDir().toString(),
        envVariables = emptyMap(),
        processType = TerminalProcessType.SHELL,
        pid = null,
      )
      val session = EchoingTerminalSession(startupOptions, fixtureScope.childScope("EchoingTerminalSession"))
      doWithCompletionFixture(project, session, fixtureScope) { fixture ->
        fixture.mockTestShellCommand(testCommandSpec)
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
    setCompletionOptions(
      showPopupAutomatically = false,
      showingMode = TerminalCommandCompletionShowingMode.ONLY_PARAMETERS,
      parentDisposable = disposable
    )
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