package com.intellij.terminal.tests.reworked.frontend.completion

import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelMachine
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.EelUserInfo
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.EelMachineResolver
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.completion.spec.ShellCompletionSuggestion
import com.intellij.terminal.frontend.view.completion.PowerShellCompletionContributor
import com.intellij.terminal.frontend.view.completion.TerminalCommandCompletionContext
import com.intellij.terminal.tests.reworked.frontend.completion.TerminalCompletionFixture.Companion.doWithCompletionFixture
import com.intellij.terminal.tests.reworked.frontend.completion.TerminalCompletionPopupTest.Companion.MAX_ITEMS_COUNT
import com.intellij.terminal.tests.reworked.util.EchoingTerminalSession
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.utils.io.createDirectory
import com.intellij.testFramework.utils.io.createFile
import com.intellij.testFramework.utils.io.deleteRecursively
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.jetbrains.plugins.terminal.block.completion.TerminalCommandCompletionShowingMode
import org.jetbrains.plugins.terminal.block.completion.powershell.PowerShellCompletionItem
import org.jetbrains.plugins.terminal.block.completion.powershell.PowerShellCompletionResultType
import org.jetbrains.plugins.terminal.block.completion.powershell.PowerShellCompletionResultWithContext
import org.jetbrains.plugins.terminal.block.completion.spec.ShellCommandSpec
import org.jetbrains.plugins.terminal.block.completion.spec.ShellCompletionSuggestion
import org.jetbrains.plugins.terminal.block.completion.spec.impl.TerminalCommandCompletionServices
import org.jetbrains.plugins.terminal.block.reworked.TerminalCommandCompletion
import org.jetbrains.plugins.terminal.block.util.TerminalDataContextUtils.isReworkedTerminalEditor
import org.jetbrains.plugins.terminal.session.impl.TerminalStartupOptionsImpl
import org.jetbrains.plugins.terminal.startup.TerminalProcessType
import org.jetbrains.plugins.terminal.view.impl.MutableTerminalOutputModel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Path
import kotlin.io.path.createTempDirectory

@TestApplication
class TerminalCompletionPopupTest {
  private val project get() = projectFixture.get()

  @TestDisposable
  private lateinit var testRootDisposable: Disposable

  val testCommandSpec = ShellCommandSpec("test_cmd") {
    subcommands {
      subcommand("status")
      subcommand("stop")
      subcommand("set")
      subcommand("sync")
      subcommand("show") {
        argument {
          optional()
          suggestions("roots", "files", "statuses")
        }
      }

      subcommand("start") {
        argument {
          optional()
          suggestions("platform/", "platform-ui/", "shared\\", "shared-ui\\")
        }
      }
    }

    subcommands {
      subcommand("bind")
      subcommand("branch")
      subcommand("build") {
        argument {
          suggestions {
            val count = MAX_ITEMS_COUNT + 10
            val items = buildList {
              repeat(count) {
                add("ab$it")
                add("ac$it")
              }
            }

            val abPriority = ShellCompletionSuggestion("ab") { priority(100) }
            val acPriority = ShellCompletionSuggestion("ac") { priority(100) }
            listOf(abPriority, acPriority) + items.map { ShellCompletionSuggestion(it) }
          }
        }
      }
    }
  }

  @Test
  fun `test completions list filtered on typing`(): Unit = doTest { fixture ->
    fixture.type("test_cmd ")
    fixture.callCompletionPopup()
    assertEquals(true, fixture.isLookupActive())
    assertThat(fixture.getLookupElements().map { it.lookupString })
      .containsExactlyInAnyOrderElementsOf(listOf("bind", "branch", "build", "set", "show", "start", "status", "stop", "sync"))

    fixture.type("s")
    assertThat(fixture.getLookupElements().map { it.lookupString })
      .containsExactlyInAnyOrderElementsOf(listOf("set", "show", "start", "status", "stop", "sync"))

    fixture.type("t")
    assertThat(fixture.getLookupElements().map { it.lookupString }).containsExactlyInAnyOrderElementsOf(listOf("start", "status", "stop"))
  }

  @Test
  fun `test completion popup shows for command starting with space`(): Unit = doTest { fixture ->
    fixture.type(" test_cmd ")
    fixture.callCompletionPopup()
    assertEquals(true, fixture.isLookupActive())
  }

  @Test
  fun `test selection returns to original item after down and up actions`(): Unit = doTest { fixture ->
    fixture.type("test_cmd ")
    fixture.callCompletionPopup()
    assertThat(fixture.getLookupElements().map { it.lookupString })
      .containsExactlyInAnyOrderElementsOf(listOf("bind", "branch", "build", "set", "show", "start", "status", "stop", "sync"))

    val firstElement = fixture.getCurrentItem()
    fixture.downCompletionPopup()
    val secondElement = fixture.getCurrentItem()
    fixture.upCompletionPopup()
    val firstAfterElement = fixture.getCurrentItem()

    assertEquals(firstElement, firstAfterElement)
    assertNotEquals(secondElement, firstAfterElement)
  }

  @Test
  fun `test completion list is re-filtered when caret moves over prefix to the left, right`(): Unit = doTest { fixture ->
    fixture.type("test_cmd ")
    fixture.callCompletionPopup()

    fixture.type("sta")
    val startResult = fixture.getLookupElements()
    assertThat(startResult.map { it.lookupString }).containsExactlyInAnyOrderElementsOf(listOf("start", "status"))

    fixture.pressLeft()
    val afterFirstLeftResult = fixture.getLookupElements()
    assertThat(afterFirstLeftResult.map { it.lookupString }).containsExactlyInAnyOrderElementsOf(listOf("start", "status", "stop"))

    fixture.pressLeft()
    val afterSecondLeftResult = fixture.getLookupElements()
    assertThat(afterSecondLeftResult.map { it.lookupString })
      .containsExactlyInAnyOrderElementsOf(listOf("set", "show", "start", "status", "stop", "sync"))

    fixture.pressRight()
    val afterRightResult = fixture.getLookupElements()
    assertEquals(afterFirstLeftResult, afterRightResult)

    fixture.pressRight()
    val afterSecondRightResult = fixture.getLookupElements()
    assertEquals(startResult, afterSecondRightResult)
  }

  @Test
  fun `test lookup remains active when caret moves into text typed before call popup`(): Unit = doTest { fixture ->
    fixture.type("test_cmd st")
    fixture.callCompletionPopup()

    val startResult = fixture.getLookupElements().map { it.lookupString }
    assertThat(startResult).containsExactlyInAnyOrderElementsOf(listOf("start", "status", "stop"))
    fixture.pressLeft()
    fixture.awaitLookupElementsEqual("set", "show", "start", "status", "stop", "sync")

    fixture.pressRight()
    assertThat(fixture.getLookupElements().map { it.lookupString }).containsExactlyInAnyOrderElementsOf(startResult)
  }

  @Test
  fun `test completion list is correctly re-filtered after pressing backspace`(): Unit = doTest { fixture ->
    fixture.type("test_cmd st")
    fixture.callCompletionPopup()

    assertThat(fixture.getLookupElements().map { it.lookupString }).containsExactlyInAnyOrderElementsOf(listOf("start", "status", "stop"))

    fixture.type("a")
    assertThat(fixture.getLookupElements().map { it.lookupString }).containsExactlyInAnyOrderElementsOf(listOf("start", "status"))

    fixture.pressBackspace()
    assertThat(fixture.getLookupElements().map { it.lookupString }).containsExactlyInAnyOrderElementsOf(listOf("start", "status", "stop"))

    fixture.pressBackspace()
    fixture.awaitLookupElementsEqual("set", "show", "start", "status", "stop", "sync")
  }

  @Test
  fun `test completion popup is reopened on any prefix change when suggestions count reach the limit`(): Unit = doTest { fixture ->
    fixture.type("test_cmd build a")
    fixture.callCompletionPopup()
    fixture.awaitLookupElementsSatisfy { items ->
      items.size == MAX_ITEMS_COUNT_AFTER_TRIM && !items.all { it.startsWith("ab") }
    }

    // Popup should reopen with items for the "ab" prefix
    fixture.type("b")
    fixture.awaitLookupElementsSatisfy { items ->
      items.size == MAX_ITEMS_COUNT_AFTER_TRIM && items.all { it.startsWith("ab") }
    }

    // Popup should reopen with items for the "a" prefix
    fixture.pressLeft()
    fixture.awaitLookupElementsSatisfy { items ->
      items.size == MAX_ITEMS_COUNT_AFTER_TRIM && !items.all { it.startsWith("ab") }
    }

    // Popup should reopen with items for the "ab" prefix
    fixture.pressRight()
    fixture.awaitLookupElementsSatisfy { items ->
      items.size == MAX_ITEMS_COUNT_AFTER_TRIM && items.all { it.startsWith("ab") }
    }

    // Popup should reopen with items for the "a" prefix
    fixture.pressBackspace()
    fixture.awaitLookupElementsSatisfy { items ->
      items.size == MAX_ITEMS_COUNT_AFTER_TRIM && !items.all { it.startsWith("ab") }
    }

    // Popup should reopen with items for the "ac" prefix
    fixture.type("c")
    fixture.awaitLookupElementsSatisfy { items ->
      items.size == MAX_ITEMS_COUNT_AFTER_TRIM && items.all { it.startsWith("ac") }
    }
  }

  @Test
  fun `test completion popup closes on empty prefix after pressing backspace`(): Unit = doTest { fixture ->
    fixture.type("test_cmd st")
    fixture.callCompletionPopup()

    fixture.pressBackspace()
    fixture.awaitLookupElementsEqual("set", "show", "start", "status", "stop", "sync")

    fixture.pressBackspace()
    fixture.awaitPendingRequestsProcessed()
    assertFalse(fixture.isLookupActive())
  }

  @Test
  fun `test completion popup closes on empty prefix after pressing left`(): Unit = doTest { fixture ->
    fixture.type("test_cmd st")
    fixture.callCompletionPopup()

    fixture.pressLeft()
    fixture.awaitLookupElementsEqual("set", "show", "start", "status", "stop", "sync")

    fixture.pressLeft()
    fixture.awaitPendingRequestsProcessed()
    assertFalse(fixture.isLookupActive())
  }

  @Test
  fun `test completion popup closes on pressing left when completion called on empty prefix`(): Unit = doTest { fixture ->
    fixture.type("test_cmd show ")
    fixture.callCompletionPopup()
    assertThat(fixture.getLookupElements().map { it.lookupString })
      .containsExactlyInAnyOrderElementsOf(listOf("roots", "files", "statuses"))

    fixture.pressLeft()
    fixture.awaitPendingRequestsProcessed()
    assertFalse(fixture.isLookupActive())
  }

  @Test
  fun `test completion popup closes on non-matching prefix`(): Unit = doTest { fixture ->
    fixture.type("test_cmd st")
    fixture.callCompletionPopup()
    assertThat(fixture.getLookupElements().map { it.lookupString }).containsExactlyInAnyOrderElementsOf(listOf("start", "status", "stop"))

    fixture.type("x")
    assertFalse(fixture.isLookupActive())
  }

  @Test
  fun `test completion popup closes when single item is fully typed`(): Unit = doTest { fixture ->
    fixture.type("test_cmd st")
    fixture.callCompletionPopup()
    assertThat(fixture.getLookupElements().map { it.lookupString }).containsExactlyInAnyOrderElementsOf(listOf("start", "status", "stop"))

    fixture.type("art")
    assertFalse(fixture.isLookupActive())
  }

  @Test
  fun `test completion popup closes when any text appears below the line with cursor`(): Unit = doTest { fixture ->
    fixture.type("test_cmd st")
    fixture.callCompletionPopup()
    assertThat(fixture.getLookupElements().map { it.lookupString }).containsExactlyInAnyOrderElementsOf(listOf("start", "status", "stop"))

    fixture.outputModel.lookupAwareUpdate(1, "some text")
    fixture.awaitPendingRequestsProcessed()
    assertFalse(fixture.isLookupActive())
  }

  @Test
  fun `test completion popup closes when whole prefix is replaced in a single update`(): Unit = doTest { fixture ->
    fixture.type("test_cmd ST")
    fixture.callCompletionPopup()
    assertThat(fixture.getLookupElements().map { it.lookupString }).containsExactlyInAnyOrderElementsOf(listOf("start", "status", "stop"))

    fixture.outputModel.lookupAwareUpdate(0, "test_cmd start")
    fixture.awaitPendingRequestsProcessed()
    assertFalse(fixture.isLookupActive())
  }

  @Test
  fun `test exact match for directory item is placed first (Unix separator)`(): Unit = doTest { fixture ->
    fixture.type("test_cmd start plat")
    fixture.callCompletionPopup()
    assertThat(fixture.getLookupElements().map { it.lookupString }).containsExactlyInAnyOrderElementsOf(listOf("platform/", "platform-ui/"))
    fixture.type("form")

    val firstElement = fixture.getCurrentItem()
    assertEquals("platform/", firstElement?.lookupString)
  }

  @Test
  fun `test exact match for directory item is placed first (Windows separator)`(): Unit = doTest { fixture ->
    fixture.type("test_cmd start sha")
    fixture.callCompletionPopup()
    assertThat(fixture.getLookupElements().map { it.lookupString }).containsExactlyInAnyOrderElementsOf(listOf("shared\\", "shared-ui\\"))
    fixture.type("red")

    val firstElement = fixture.getCurrentItem()
    assertEquals("shared\\", firstElement?.lookupString)
  }

  @Test
  fun `test terminal LookupElement#object is ShellCompletionSuggestion`(): Unit = doTest { fixture ->
    fixture.type("test_cmd st")
    fixture.callCompletionPopup()
    val elements = fixture.getLookupElements()
    assertThat(elements)
      .isNotEmpty
      .allMatch { it.`object` is ShellCompletionSuggestion }
  }

  @Test
  fun `test TerminalCommandCompletion#LAST_SELECTED_ITEM_KEY is updated in the lookup on selected item change`(): Unit = doTest { fixture ->
    fixture.type("test_cmd st")
    fixture.callCompletionPopup()

    // Check that the initial selected item value is set
    val lookup = fixture.getActiveLookup() ?: error("No active lookup")
    assertThat(lookup.items.map { it.lookupString })
      .hasSameElementsAs(listOf("start", "status", "stop"))
    val firstSelectedItem = lookup.getUserData(TerminalCommandCompletion.LAST_SELECTED_ITEM_KEY)
    assertThat(firstSelectedItem).isNotNull

    // Narrow down the prefix and check that the selected item value is updated
    fixture.type("o")
    assertThat(lookup.items.map { it.lookupString })
      .hasSameElementsAs(listOf("stop"))
    val secondSelectedItem = lookup.getUserData(TerminalCommandCompletion.LAST_SELECTED_ITEM_KEY)
    assertThat(secondSelectedItem)
      .isNotNull
      .matches { it?.lookupString == "stop" }
      .isNotEqualTo(firstSelectedItem)

    // Type an unrelated prefix to close the popup and check that the last selected item stay the same.
    fixture.type(" ")
    assertThat(lookup.isLookupDisposed).isTrue
    val lastSelectedItem = lookup.getUserData(TerminalCommandCompletion.LAST_SELECTED_ITEM_KEY)
    assertThat(lastSelectedItem)
      .isNotNull
      .isEqualTo(secondSelectedItem)
  }

  @Test
  fun `test file names are suggested as a fallback when there is no command`(): Unit = doTest { fixture ->
    val tempDir = createTempDir().also {
      it.createFile("file.txt")
      it.createDirectory("figures")
      it.createDirectory("files")
      it.createDirectory("dir")
      it.createFile(".hidden")
    }

    fixture.type("$tempDir/fi")
    fixture.callCompletionPopup()
    val separator = File.separator
    assertThat(fixture.getLookupElements().map { it.lookupString })
      .hasSameElementsAs(listOf("file.txt", "figures$separator", "files$separator"))
  }

  @Test
  fun `test file names are suggested as a fallback after unknown command`(): Unit = doTest { fixture ->
    val tempDir = createTempDir().also {
      it.createFile("file.txt")
      it.createDirectory("figures")
      it.createDirectory("files")
      it.createDirectory("dir")
      it.createFile(".hidden")
    }

    fixture.type("some_unknown_command $tempDir/fi")
    fixture.callCompletionPopup()
    val separator = File.separator
    assertThat(fixture.getLookupElements().map { it.lookupString })
      .hasSameElementsAs(listOf("file.txt", "figures$separator", "files$separator"))
  }

  @Test
  fun `test PowerShell directory suggestion uses session Eel OS separator`() {
    assertPowerShellDirectorySeparator(EelOsFamily.Windows, expectedSeparator = "\\")
    assertPowerShellDirectorySeparator(EelOsFamily.Posix, expectedSeparator = "/")
  }

  @Test
  fun `test PowerShell completion throws without TerminalCommandCompletionServices`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val fixtureScope = childScope("TerminalCompletionFixture-missing-services")
    var completionRequested = false
    val startupOptions = TerminalStartupOptionsImpl(
      shellCommand = listOf("pwsh"),
      workingDirectory = "fakeDir",
      envVariables = emptyMap(),
      processType = TerminalProcessType.SHELL,
      pid = null,
    )
    val session = EchoingTerminalSession(
      startupOptions = startupOptions,
      coroutineScope = fixtureScope.childScope("EchoingTerminalSession"),
      powerShellCompletionProvider = {
        completionRequested = true
        PowerShellCompletionResultWithContext("dir ", 4, 4, 0, emptyList())
      },
    )
    doWithCompletionFixture(project, session, fixtureScope) { fixture ->
      fixture.awaitShellIntegrationFeaturesInitialized()
      fixture.view.outputEditor.putUserData(TerminalCommandCompletionServices.KEY, null)
      val context = TerminalCommandCompletionContext(
        project = project,
        terminalView = fixture.view,
        editor = fixture.view.outputEditor,
        outputModel = fixture.outputModel,
        shellIntegration = fixture.view.shellIntegrationDeferred.await(),
        commandStartOffset = fixture.outputModel.startOffset,
        initialCursorOffset = fixture.outputModel.cursorOffset,
        commandText = "",
        isAutoPopup = false,
      )

      assertThatThrownBy {
        timeoutRunBlocking {
          PowerShellCompletionContributor().getCompletionSuggestions(context)
        }
      }
        .isInstanceOf(IllegalStateException::class.java)
        .hasMessageContaining("No TerminalCommandCompletionServices")
      assertFalse(completionRequested)
    }
  }

  private fun assertPowerShellDirectorySeparator(osFamily: EelOsFamily, expectedSeparator: String) = timeoutRunBlocking(context = Dispatchers.EDT) {
    val fixtureScope = childScope("TerminalCompletionFixture-$osFamily")
    val startupOptions = TerminalStartupOptionsImpl(
      shellCommand = listOf("pwsh"),
      workingDirectory = "fakeDir",
      envVariables = emptyMap(),
      processType = TerminalProcessType.SHELL,
      pid = null,
    )
    val stubDescriptor = registerStubEelDescriptor(osFamily)
    val completionResult = PowerShellCompletionResultWithContext(
      commandText = "dir ",
      cursorIndex = 4,
      replacementIndex = 4,
      replacementLength = 0,
      matches = listOf(
        PowerShellCompletionItem(
          value = "src",
          presentableText = "src",
          type = PowerShellCompletionResultType.PROVIDER_CONTAINER,
        ),
        PowerShellCompletionItem(
          value = "docs",
          presentableText = "docs",
          type = PowerShellCompletionResultType.PROVIDER_CONTAINER,
        ),
      ),
    )
    val session = EchoingTerminalSession(
      startupOptions = startupOptions,
      coroutineScope = fixtureScope.childScope("EchoingTerminalSession"),
      eelDescriptor = stubDescriptor,
      powerShellCompletionProvider = { completionResult },
    )
    doWithCompletionFixture(project, session, fixtureScope) { fixture ->
      fixture.setCompletionOptions(
        showPopupAutomatically = false,
        showingMode = TerminalCommandCompletionShowingMode.ONLY_PARAMETERS,
        parentDisposable = testRootDisposable,
      )
      fixture.awaitShellIntegrationFeaturesInitialized()

      fixture.type("dir ")
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .containsExactlyInAnyOrder("src$expectedSeparator", "docs$expectedSeparator")
      fixture.insertCompletionItem("src$expectedSeparator")
      fixture.assertCommandTextState("dir src$expectedSeparator<cursor>")
    }
  }

  private fun doTest(block: suspend (TerminalCompletionFixture) -> Unit) = timeoutRunBlocking(context = Dispatchers.EDT) {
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
      fixture.setCompletionOptions(
        showPopupAutomatically = false,
        showingMode = TerminalCommandCompletionShowingMode.ONLY_PARAMETERS,
        parentDisposable = testRootDisposable
      )
      fixture.awaitShellIntegrationFeaturesInitialized()

      block(fixture)
    }
  }

  private fun registerStubEelDescriptor(osFamily: EelOsFamily): EelDescriptor {
    val stubDescriptor = object : EelDescriptor {
      override val name: String = "test-$osFamily"
      override val osFamily: EelOsFamily = osFamily
    }
    val homePath = if (osFamily == EelOsFamily.Windows) """C:\Users\test""" else "/home/test"
    val stubUserInfo = mock<EelUserInfo> {
      on { home } doReturn EelPath.parse(homePath, stubDescriptor)
    }
    val stubEelApi = mock<EelApi> {
      on { descriptor } doReturn stubDescriptor
      on { userInfo } doReturn stubUserInfo
    }
    val stubMachine = object : EelMachine {
      override val internalName: String = "test-machine-$osFamily"
      override val isConnected: Boolean = true
      override suspend fun toEelApi(descriptor: EelDescriptor): EelApi = stubEelApi
      override fun ownsDescriptor(descriptor: EelDescriptor): Boolean = descriptor === stubDescriptor
    }
    ExtensionPointName.create<EelMachineResolver>("com.intellij.eelMachineResolver").point.registerExtension(
      object : EelMachineResolver {
        override fun getResolvedEelMachine(eelDescriptor: EelDescriptor): EelMachine? = stubMachine.takeIf { eelDescriptor === stubDescriptor }
        override suspend fun resolveEelMachine(eelDescriptor: EelDescriptor): EelMachine? = getResolvedEelMachine(eelDescriptor)
        override suspend fun resolveEelMachineByInternalName(internalName: String): EelMachine? = stubMachine.takeIf { internalName == it.internalName }
      },
      testRootDisposable,
    )
    return stubDescriptor
  }

  private fun createTempDir(): Path {
    return createTempDirectory().also {
      Disposer.register(testRootDisposable) { it.deleteRecursively() }
    }
  }

  private fun MutableTerminalOutputModel.lookupAwareUpdate(absoluteLineIndex: Long, text: String) {
    val doUpdate = {
      this.updateContent(absoluteLineIndex, text, emptyList())
      this.updateCursorPosition(absoluteLineIndex, text.length)
    }
    val lookup = LookupManager.getInstance(project).activeLookup
    if (lookup != null && lookup.editor.isReworkedTerminalEditor) {
      lookup.performGuardedChange(doUpdate)
    }
    else {
      doUpdate()
    }
  }

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)

    /** Max items count to be shown in lookup */
    private val MAX_ITEMS_COUNT = Registry.intValue("ide.completion.variant.limit")

    /** Once [MAX_ITEMS_COUNT] limit is reached, lookup trims half of the items and this value becomes true max size */
    private val MAX_ITEMS_COUNT_AFTER_TRIM = MAX_ITEMS_COUNT / 2
  }
}