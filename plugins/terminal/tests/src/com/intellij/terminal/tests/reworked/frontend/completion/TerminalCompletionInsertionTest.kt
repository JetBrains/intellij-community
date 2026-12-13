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
import org.jetbrains.plugins.terminal.block.completion.spec.ShellCommandSpec
import org.jetbrains.plugins.terminal.block.completion.spec.ShellCompletionSuggestion
import org.jetbrains.plugins.terminal.view.TerminalOffset
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import kotlin.time.Duration.Companion.seconds

@TestApplication
internal class TerminalCompletionInsertionTest {
  private val project get() = projectFixture.get()

  @TestDisposable
  private lateinit var testRootDisposable: Disposable

  val testCommandSpec = ShellCommandSpec("test_cmd") {
    subcommands {
      subcommand("status") {
        argument {
          suggestions("single-suggestion")
        }
      }
      subcommand("stop") {
        argument {
          suggestions("platform/", "platform-ui/", "shared\\", "shared-ui\\")
        }
      }
      subcommand("start") {
        argument {
          suggestions("app", "application")
        }
      }
      subcommand("with-cursor-single") {
        argument {
          suggestions {
            listOf(ShellCompletionSuggestion("suggestionAfter") { insertValue("suggestion{cursor}After") })
          }
        }
      }
      subcommand("with-cursor-double") {
        argument {
          suggestions {
            listOf(
              ShellCompletionSuggestion("suggestion"),
              ShellCompletionSuggestion("suggestionAfter") {
                priority(100)
                insertValue("suggestion{cursor}After")
              }
            )
          }
        }
      }
      subcommand("custom-insert-value") {
        argument {
          suggestions {
            listOf(
              ShellCompletionSuggestion("files") {
                priority(100)
                insertValue("someCustomInsertValue")
              },
              ShellCompletionSuggestion("figures")
            )
          }
        }
      }
      subcommand("insert-value-no-escape") {
        argument {
          suggestions {
            listOf(
              ShellCompletionSuggestion("files") {
                priority(100)
                insertValue("files '{cursor}'")
              },
              ShellCompletionSuggestion("figures")
            )
          }
        }
      }
      subcommand("insert-value-control-chars") {
        argument {
          suggestions {
            listOf(
              ShellCompletionSuggestion("files") {
                priority(100)
                insertValue("a${KILL_LINE}b")
              },
              ShellCompletionSuggestion("figures")
            )
          }
        }
      }
      subcommand("control-chars") {
        argument {
          suggestions {
            listOf(
              ShellCompletionSuggestion("zzbeta${KILL_LINE}id$ACCEPT_LINE") {
                priority(100)
              },
              ShellCompletionSuggestion("zzalpha")
            )
          }
        }
      }
    }
  }

  @Test
  fun `test completion item inserted on insert suggestion action`(): Unit = doTest { fixture ->
    fixture.type("test_cmd st")
    fixture.callCompletionPopup()
    val lookup = fixture.assertActiveLookupItems("start", "status", "stop")

    val selectedItem = lookup.currentItem ?: error("No selected item")
    fixture.insertSelectedItem()

    fixture.assertOutputModelState("test_cmd ${selectedItem.lookupString}")
  }

  @Test
  fun `test single matching completion item inserted automatically on invoking completion action`(): Unit = doTest { fixture ->
    fixture.type("test_cmd status single")
    fixture.callCompletionPopup(waitForPopup = false)

    fixture.assertOutputModelState("test_cmd status single-suggestion")
  }

  @Test
  fun `test Enter key event is sent after inserting fully matching completion item`(): Unit = doTest { fixture ->
    fixture.type("test_cmd start a")
    fixture.callCompletionPopup()
    fixture.assertActiveLookupItems("app", "application")

    fixture.type("pp")
    fixture.insertSelectedItem()

    fixture.assertOutputModelState("test_cmd start app\n")
  }

  @Test
  fun `test Enter key event is sent after inserting directory name without file separator (Unix)`(): Unit = doTest { fixture ->
    fixture.type("test_cmd stop plat")
    fixture.callCompletionPopup()
    fixture.assertActiveLookupItems("platform/", "platform-ui/")

    fixture.type("form")
    fixture.insertSelectedItem()

    fixture.assertOutputModelState("test_cmd stop platform/\n")
  }

  @Test
  fun `test Enter key event is sent after inserting directory name without file separator (Windows)`() {
    doTest(isPowerShell = true) { fixture ->
      fixture.type("test_cmd stop sha")
      fixture.callCompletionPopup()
      fixture.assertActiveLookupItems("shared\\", "shared-ui\\")

      fixture.type("red")
      fixture.insertSelectedItem()

      fixture.assertOutputModelState("test_cmd stop shared\\\n")
    }
  }

  @Test
  fun `test cursor placed correctly after inserting suggestion with custom cursor position`(): Unit = doTest { fixture ->
    fixture.completeAndInsertSelectedItem(
      "test_cmd with-cursor-double sugg",
      expectedSelectedItem = "suggestionAfter",
      expectedItems = listOf("suggestion", "suggestionAfter"),
    )

    fixture.assertOutputModelState("test_cmd with-cursor-double suggestionAfter", cursorBeforeEnd = 5) // cursor is before 'After'
  }

  @Test
  fun `test cursor placed correctly after auto-inserting single suggestion with custom cursor position`(): Unit = doTest { fixture ->
    fixture.type("test_cmd with-cursor-single sugg")
    fixture.callCompletionPopup(waitForPopup = false)

    fixture.assertOutputModelState("test_cmd with-cursor-single suggestionAfter", cursorBeforeEnd = 5) // cursor is before 'After'
  }

  @Test
  fun `test suggestion name is used for prefix matching but custom insert value is inserted`(): Unit = doTest { fixture ->
    fixture.completeAndInsertSelectedItem(
      "test_cmd custom-insert-value fi",
      expectedSelectedItem = "files",
      expectedItems = listOf("figures", "files"),
    )

    fixture.assertOutputModelState("test_cmd custom-insert-value someCustomInsertValue")
  }

  @Test
  fun `test insert value is inserted unescaped`(): Unit = doTest { fixture ->
    fixture.completeAndInsertSelectedItem(
      "test_cmd insert-value-no-escape fi",
      expectedSelectedItem = "files",
      expectedItems = listOf("figures", "files"),
    )

    fixture.assertOutputModelState("test_cmd insert-value-no-escape files ''", cursorBeforeEnd = 1)
  }

  @Test
  fun `test control characters are escaped on insertion`(): Unit = doTest { fixture ->
    fixture.completeAndInsertSelectedItem("test_cmd control-chars zz", expectedSelectedItem = "zzbeta${KILL_LINE}id$ACCEPT_LINE")

    fixture.assertOutputModelState("""test_cmd control-chars zzbeta$'\025'id$'\017'""")
  }

  // PowerShell wraps the token in single quotes, where a control character has no literal form.
  @Test
  fun `test control characters are removed on insertion (Windows)`() {
    doTest(isPowerShell = true) { fixture ->
      fixture.completeAndInsertSelectedItem("test_cmd control-chars zz", expectedSelectedItem = "zzbeta${KILL_LINE}id$ACCEPT_LINE")

      fixture.assertOutputModelState("test_cmd control-chars 'zzbetaid'", cursorBeforeEnd = 1)
    }
  }

  // A custom insert value is the final shell text. `$'...'` is an escape only outside quotes, and this
  // path cannot know the quoting, so the control character is removed instead.
  @Test
  fun `test control characters are removed from an insert value that skips escaping`(): Unit = doTest { fixture ->
    fixture.completeAndInsertSelectedItem("test_cmd insert-value-control-chars fi", expectedSelectedItem = "files")

    fixture.assertOutputModelState("test_cmd insert-value-control-chars ab")
  }

  /**
   * Types [typed], opens the completion popup, checks its selected item and inserts it.
   * When [expectedItems] is not null, also checks that the popup shows exactly these items.
   */
  private suspend fun TerminalCompletionFixture.completeAndInsertSelectedItem(
    typed: String,
    expectedSelectedItem: String,
    expectedItems: List<String>? = null,
  ) {
    type(typed)
    callCompletionPopup()
    if (expectedItems != null) {
      assertActiveLookupItems(*expectedItems.toTypedArray())
    }
    assertThat(getCurrentItem()?.lookupString).isEqualTo(expectedSelectedItem)
    insertSelectedItem()
  }

  /** Waits until the output model holds [expectedText] with the cursor [cursorBeforeEnd] characters before its end. */
  private suspend fun TerminalCompletionFixture.assertOutputModelState(expectedText: String, cursorBeforeEnd: Int = 0) {
    val expectedCursorOffset = TerminalOffset.of(expectedText.length.toLong() - cursorBeforeEnd)
    val conditionMet = awaitOutputModelState(3.seconds, waitAdditionally = true) { model ->
      val text = model.getText(model.startOffset, model.endOffset).toString()
      expectedText == text && model.cursorOffset == expectedCursorOffset
    }

    val model = outputModel
    assertThat(conditionMet)
      .overridingErrorMessage {
        """
        Output model text doesn't match expected text.
        Current text: '${model.getText(model.startOffset, model.endOffset)}', cursor offset: ${model.cursorOffset}
        Expected text: '$expectedText', cursor offset: $expectedCursorOffset
      """.trimIndent()
      }
      .isTrue
  }

  private fun doTest(isPowerShell: Boolean = false, block: suspend (TerminalCompletionFixture) -> Unit) {
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val shellCommand = if (isPowerShell) listOf("powershell.exe") else ZSH_LOGIN_COMMAND
      doWithManualCompletionFixture(project, testCommandSpec, createTempDir(), testRootDisposable, shellCommand, block)
    }
  }

  private fun createTempDir(): Path {
    return createTempDirectory().also {
      Disposer.register(testRootDisposable) { it.deleteRecursively() }
    }
  }

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }
}