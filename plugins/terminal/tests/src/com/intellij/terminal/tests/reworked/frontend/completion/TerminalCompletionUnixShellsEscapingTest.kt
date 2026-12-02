package com.intellij.terminal.tests.reworked.frontend.completion

import com.intellij.codeInsight.lookup.LookupElementPresentation
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.tests.reworked.frontend.completion.TerminalCompletionFixture.Companion.doWithCompletionFixture
import com.intellij.terminal.tests.reworked.util.EchoingTerminalSession
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.block.completion.TerminalCommandCompletionShowingMode
import org.jetbrains.plugins.terminal.session.impl.TerminalStartupOptionsImpl
import org.jetbrains.plugins.terminal.startup.TerminalProcessType
import org.junit.jupiter.api.Test

@TestApplication
internal class TerminalCompletionUnixShellsEscapingTest {
  private val project get() = projectFixture.get()

  @TestDisposable
  private lateinit var testRootDisposable: Disposable

  @Test
  fun `suggestion is inserted as is if there is a starting quote`() {
    doTest { fixture ->
      fixture.mockSuggestions(
        prefixReplacementIndex = 7,
        "with spaces",
        "dummy"
      )
      fixture.type("test_cmd '~/docs/")
      fixture.callCompletionPopup()
      fixture.insertCompletionItem("with spaces")
      fixture.assertCommandTextState("test_cmd '~/docs/with spaces<cursor>")
    }
  }

  @Test
  fun `special characters are escaped with backspaces on insertion`() {
    doTest { fixture ->
      val item = $$"with {special) $chars?"
      fixture.mockSuggestions(
        prefixReplacementIndex = 0,
        item,
        "dummy"
      )
      fixture.type("test_cmd ")
      fixture.callCompletionPopup()
      fixture.insertCompletionItem(item)
      fixture.assertCommandTextState($$"""test_cmd with\ \{special\)\ \$chars\?<cursor>""")
    }
  }

  @Test
  fun `special characters are escaped with backspaces on insertion (with additional prefix)`() {
    doTest { fixture ->
      val item = $$"with {special) $chars?"
      fixture.mockSuggestions(
        prefixReplacementIndex = 7,
        item,
        "dummy"
      )
      fixture.type("test_cmd ~/docs/")
      fixture.callCompletionPopup()
      fixture.insertCompletionItem(item)
      fixture.assertCommandTextState($$"""test_cmd ~/docs/with\ \{special\)\ \$chars\?<cursor>""")
    }
  }

  @Test
  fun `exclamation mark is escaped on insertion`() {
    doTest { fixture ->
      val item = "with! !some te!xt"
      fixture.mockSuggestions(
        prefixReplacementIndex = 0,
        item,
        "dummy"
      )
      fixture.type("test_cmd ")
      fixture.callCompletionPopup()
      fixture.insertCompletionItem(item)
      fixture.assertCommandTextState("""test_cmd with\!\ \!some\ te\!xt<cursor>""")
    }
  }

  @Test
  fun `control characters are escaped on insertion`() {
    doTest { fixture ->
      val item = "zzbeta${KILL_LINE}id$ACCEPT_LINE"
      fixture.mockSuggestions(
        prefixReplacementIndex = 0,
        item,
        "dummy"
      )
      fixture.type("test_cmd ")
      fixture.callCompletionPopup()
      fixture.insertCompletionItem(item)
      fixture.assertCommandTextState("""test_cmd zzbeta$'\025'id$'\017'<cursor>""")
    }
  }

  @Test
  fun `the popup shows the escaped control characters`() {
    doTest { fixture ->
      val item = "zzbeta${KILL_LINE}id$ACCEPT_LINE"
      fixture.mockSuggestions(
        prefixReplacementIndex = 0,
        item,
        "dummy"
      )
      fixture.type("test_cmd ")
      fixture.callCompletionPopup()

      val element = fixture.getLookupElements().single { it.lookupString == item }
      val presentation = LookupElementPresentation()
      element.renderElement(presentation)
      assertThat(presentation.itemText).isEqualTo("""zzbeta$'\025'id$'\017'""")
    }
  }

  private fun doTest(block: suspend (TerminalCompletionFixture) -> Unit) = timeoutRunBlocking(context = Dispatchers.EDT) {
    val fixtureScope = childScope("TerminalCompletionFixture")
    val startupOptions = TerminalStartupOptionsImpl(
      shellCommand = listOf("/bin/zsh", "--login", "-i"),
      workingDirectory = System.getProperty("user.home"),
      envVariables = emptyMap(),
      processType = TerminalProcessType.SHELL,
      pid = null,
    )
    val session = EchoingTerminalSession(startupOptions, fixtureScope.childScope("EchoingTerminalSession"))
    doWithCompletionFixture(project, session, fixtureScope) { fixture ->
      fixture.setCompletionOptions(
        showPopupAutomatically = false,
        showingMode = TerminalCommandCompletionShowingMode.ONLY_PARAMETERS,
        parentDisposable = testRootDisposable
      )
      fixture.awaitShellIntegrationFeaturesInitialized()

      block(fixture)
    }
  }

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }
}
