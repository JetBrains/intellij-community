// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.frontend.completion

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.platform.eel.EelPlatform
import com.intellij.platform.eel.fs.separator
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.tests.eel.TerminalTestApplicationWithEel
import com.intellij.terminal.tests.eel.util.listAvailablePowerShellPaths
import com.intellij.terminal.tests.reworked.frontend.completion.TerminalCompletionFixture.Companion.doWithCompletionFixture
import com.intellij.terminal.tests.reworked.util.TerminalSessionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.utils.io.createDirectory
import com.intellij.testFramework.utils.io.createFile
import com.intellij.util.PathUtil
import com.jediterm.core.util.TermSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.ShellStartupOptions
import org.jetbrains.plugins.terminal.block.completion.TerminalCommandCompletionShowingMode
import org.jetbrains.plugins.terminal.view.shellIntegration.TerminalCommandExecutionListener
import org.jetbrains.plugins.terminal.view.shellIntegration.TerminalCommandFinishedEvent
import org.jetbrains.plugins.terminal.view.shellIntegration.TerminalOutputStatus
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.DynamicContainer
import org.junit.jupiter.api.DynamicNode
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.params.ParameterizedClass
import java.nio.file.Files
import java.nio.file.Path
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.seconds

@TerminalTestApplicationWithEel
@ParameterizedClass
internal class PowerShellCompletionTest(private val eelHolder: EelHolder) {
  private val project: Project by projectFixture()
  private val tempRootDir: Path by tempPathFixture()

  private val separator: String
    get() = eelHolder.eel.fs.separator.toString()

  @TestFactory
  fun powerShellCompletion(): List<DynamicNode> {
    val shellPaths = timeoutRunBlocking {
      listAvailablePowerShellPaths(eelHolder.eel)
    }
    if (shellPaths.isEmpty()) {
      return listOf(
        DynamicTest.dynamicTest("PowerShell unavailable") {
          Assumptions.abort("PowerShell is not available on ${eelHolder.eel.descriptor}")
        }
      )
    }
    return shellPaths.map { shellPath ->
      DynamicContainer.dynamicContainer(shellPath.toString(), createTestCases(shellPath))
    }
  }

  private fun createTestCases(shellPath: EelPath): List<DynamicTest> = listOf(
    powerShellCase(shellPath, "check command names are suggested and inserted correctly") { fixture ->
      fixture.type("Get-P")
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .contains("Get-Process", "Get-Package", "Get-PSDrive")

      fixture.insertCompletionItem("Get-Process")
      fixture.assertCommandTextState("Get-Process<cursor>")
    },
    powerShellCase(shellPath, "check built-in variables are suggested and inserted correctly") { fixture ->
      fixture.type($$"echo $PS")
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .contains("PSVersionTable")

      fixture.insertCompletionItem("PSVersionTable")
      fixture.assertCommandTextState($$"echo $PSVersionTable<cursor>")
    },
    powerShellCase(shellPath, "check method names are suggested and inserted correctly") { fixture ->
      fixture.type("""
        "aaa".
      """.trimIndent())
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .contains("Equals", "Length", "GetType")

      fixture.insertCompletionItem("Equals")
      fixture.assertCommandTextState("""
        "aaa".Equals(<cursor>
      """.trimIndent())
    },
    powerShellCase(shellPath, "check properties of variables are suggested and inserted correctly") { fixture ->
      fixture.type($$"$host.")
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .contains("Version", "Name", "UI")

      fixture.insertCompletionItem("Version")
      fixture.assertCommandTextState($$"$host.Version<cursor>")
    },
    powerShellCase(shellPath, "check cmdlet options are suggested and inserted correctly") { fixture ->
      fixture.type("Get-Content -")
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .contains("Path", "Filter", "Encoding")

      fixture.insertCompletionItem("Path")
      fixture.assertCommandTextState("Get-Content -Path<cursor>")
    },
    powerShellCase(shellPath, "check namespace names are suggested and inserted correctly") { fixture ->
      fixture.type("[System")
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .contains("System", "SystemEvents")

      fixture.insertCompletionItem("SystemEvents")
      fixture.assertCommandTextState("[Microsoft.Win32.SystemEvents<cursor>")
    },
    powerShellCase(shellPath, "check type names are suggested and inserted correctly") { fixture ->
      fixture.type("[System.Text.")
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .contains("Encoder", "Decoder")

      fixture.insertCompletionItem("Encoder")
      fixture.assertCommandTextState("[System.Text.Encoder<cursor>")
    },
    powerShellCase(shellPath, "check static members are suggested and inserted correctly") { fixture ->
      fixture.type("[Math]::")
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .contains("Abs", "Sqrt", "PI")

      fixture.insertCompletionItem("Abs")
      fixture.assertCommandTextState("[Math]::Abs(<cursor>")
    },
    powerShellCase(shellPath, "check enum values are suggested and inserted correctly") { fixture ->
      fixture.type("Set-ExecutionPolicy ")
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .contains("AllSigned", "Bypass", "Restricted")

      fixture.insertCompletionItem("AllSigned")
      fixture.assertCommandTextState("Set-ExecutionPolicy AllSigned<cursor>")
    },
    powerShellCase(shellPath, "check history names are suggested and inserted correctly") { fixture ->
      fixture.executeCommandAndAwaitNextPrompt("ls")
      fixture.executeCommandAndAwaitNextPrompt("pwd")

      fixture.type("#")
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .hasSameElementsAs(listOf("ls", "pwd"))

      fixture.insertCompletionItem("pwd")
      fixture.assertCommandTextState("pwd<cursor>")
    },
    // PowerShell adds aliases for common Unix commands that point to PowerShell cmdlets on Windows.
    powerShellCase(shellPath, "check PowerShell aliases are recognized") { fixture ->
      when (eelHolder.eel.platform) {
        is EelPlatform.Windows -> Unit
        is EelPlatform.Posix -> Assumptions.abort("PowerShell defines Unix command aliases only on Windows")
      }

      fixture.type("ls -")
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .contains("Name", "Path", "Attributes")   // PowerShell `Get-ChildItem` options
        .doesNotContain("-a", "-l", "a", "l")     // Unix `ls` options
    },
    powerShellCase(shellPath, "check properties are suggested in pipeline and inserted correctly") { fixture ->
      fixture.type("Get-Process | Select-Object ")
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .contains("Id", "ProcessName", "CPU")

      fixture.insertCompletionItem("ProcessName")
      fixture.assertCommandTextState("Get-Process | Select-Object ProcessName<cursor>")
    },
    powerShellCase(shellPath, "check options are suggested on the next line after continuation and inserted correctly") { fixture ->
      fixture.type("Get-Content `")
      fixture.pressEnter()
      fixture.type("-")

      fixture.awaitOutputModelState(3.seconds) { model ->
        val text = model.getText(model.startOffset, model.endOffset)
        text.contains(">> -")  // Check that line continuation is present
      }

      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .contains("Path", "Filter", "Encoding")

      fixture.insertCompletionItem("Path")
      fixture.assertCommandTextState("Get-Content `\n>> -Path<cursor>")
    },
    powerShellCase(shellPath, "check files are suggested for absolute path with Windows file separator and inserted correctly") { fixture ->
      when (eelHolder.eel.platform) {
        is EelPlatform.Windows -> Unit
        is EelPlatform.Posix -> Assumptions.abort("Backslash path separator requires a Windows target environment")
      }

      val tempDir = createTempDir {
        it.createFile("file.txt")
        it.createDirectory("dir")
        it.createFile(".hidden")
      }

      fixture.type("dir $tempDir\\")
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .hasSameElementsAs(listOf("file.txt", "dir\\", ".hidden"))

      fixture.insertCompletionItem("file.txt")
      fixture.assertCommandTextState("dir $tempDir\\file.txt<cursor>")
    },
    powerShellCase(shellPath, "check files are suggested for absolute path with Unix file separator and inserted correctly") { fixture ->
      val tempDir = createTempDir {
        it.createFile("file.txt")
        it.createDirectory("dir")
        it.createFile(".hidden")
      }

      fixture.type("dir $tempDir/")
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .hasSameElementsAs(listOf("file.txt", "dir$separator", ".hidden"))

      fixture.insertCompletionItem("dir$separator")
      fixture.assertCommandTextState("dir $tempDir${separator}dir${separator}<cursor>")
    },
    powerShellCase(shellPath, "check files are suggested after no prefix and inserted correctly") { fixture ->
      val tempDir = createTempDir {
        it.createFile("file.txt")
        it.createDirectory("dir")
        it.createFile(".hidden")
      }

      fixture.executeCommandAndAwaitNextPrompt("cd $tempDir")

      fixture.type("dir ")
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .contains("file.txt", "dir${separator}", ".hidden")

      fixture.insertCompletionItem("file.txt")
      fixture.assertCommandTextState("dir .${separator}file.txt<cursor>")
    },
    powerShellCase(shellPath, "check files are suggested after relative file prefix and inserted correctly") { fixture ->
      val tempDir = createTempDir {
        it.createFile("file1.txt")
        it.createFile("file2.log")
        it.createDirectory("figures")
        it.createFile(".hidden")
      }

      fixture.executeCommandAndAwaitNextPrompt("cd $tempDir")

      fixture.type("dir fi")
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .hasSameElementsAs(listOf("file1.txt", "file2.log", "figures$separator"))

      fixture.insertCompletionItem("file1.txt")
      fixture.assertCommandTextState("dir .${separator}file1.txt<cursor>")
    },
    powerShellCase(shellPath, "check files are suggested after dot based relative path prefix and inserted correctly") { fixture ->
      val tempDir = createTempDir {
        it.createFile("file.txt")
        it.createDirectory("dir")
        it.createFile(".hidden")
      }

      fixture.executeCommandAndAwaitNextPrompt("cd $tempDir")

      fixture.type("dir ./")
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .contains("file.txt", "dir$separator", ".hidden")

      fixture.insertCompletionItem("dir$separator")
      fixture.assertCommandTextState("dir .${separator}dir${separator}<cursor>")
    },
    powerShellCase(shellPath, "check files are suggested after double quote and directory inserted correctly") { fixture ->
      val tempDir = createTempDir {
        it.createFile("file with spaces.txt")
        it.createFile("abcde.txt")
        it.createDirectory("dir")
      }

      fixture.type("dir \"$tempDir/")
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .contains("file with spaces.txt", "abcde.txt", "dir$separator")

      fixture.insertCompletionItem("dir$separator")
      fixture.assertCommandTextState("dir \"$tempDir${separator}dir${separator}<cursor>\"")
    },
    powerShellCase(shellPath, "check files are suggested after single quote and directory inserted correctly") { fixture ->
      val tempDir = createTempDir {
        it.createFile("file with spaces.txt")
        it.createFile("abcde.txt")
        it.createDirectory("dir")
      }

      fixture.type("dir '$tempDir/")
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .contains("file with spaces.txt", "abcde.txt", "dir$separator")

      fixture.insertCompletionItem("dir$separator")
      fixture.assertCommandTextState("dir '$tempDir${separator}dir${separator}<cursor>'")
    },
    powerShellCase(shellPath, "check files are suggested inside double quotes and directory inserted correctly") { fixture ->
      val tempDir = createTempDir {
        it.createFile("file with spaces.txt")
        it.createFile("abcde.txt")
        it.createDirectory("dir")
      }

      fixture.type("""
        dir "$tempDir/"
      """.trimIndent())
      fixture.pressLeft()
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .contains("file with spaces.txt", "abcde.txt", "dir$separator")

      fixture.insertCompletionItem("dir$separator")
      fixture.assertCommandTextState("dir \"$tempDir${separator}dir${separator}<cursor>\"")
    },
    powerShellCase(shellPath, "check files are suggested inside single quotes and directory inserted correctly") { fixture ->
      val tempDir = createTempDir {
        it.createFile("file with spaces.txt")
        it.createFile("abcde.txt")
        it.createDirectory("dir")
      }

      fixture.type("""
        dir '$tempDir/'
      """.trimIndent())
      fixture.pressLeft()
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .contains("file with spaces.txt", "abcde.txt", "dir$separator")

      fixture.insertCompletionItem("dir$separator")
      fixture.assertCommandTextState("dir '$tempDir${separator}dir${separator}<cursor>'")
    },
    powerShellCase(shellPath, "check files are suggested inside double quotes and file name is inserted correctly") { fixture ->
      val tempDir = createTempDir {
        it.createFile("file with spaces.txt")
        it.createFile("abcde.txt")
        it.createDirectory("dir")
      }

      fixture.type("""
        dir "$tempDir/"
      """.trimIndent())
      fixture.pressLeft()
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .contains("file with spaces.txt", "abcde.txt", "dir$separator")

      fixture.insertCompletionItem("abcde.txt")
      fixture.assertCommandTextState("dir \"$tempDir${separator}abcde.txt<cursor>\"")
    },
    powerShellCase(shellPath, "check files are suggested inside single quotes and file name is inserted correctly") { fixture ->
      val tempDir = createTempDir {
        it.createFile("file with spaces.txt")
        it.createFile("abcde.txt")
        it.createDirectory("dir")
      }

      fixture.type("""
        dir '$tempDir/'
      """.trimIndent())
      fixture.pressLeft()
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .contains("file with spaces.txt", "abcde.txt", "dir$separator")

      fixture.insertCompletionItem("dir$separator")
      fixture.assertCommandTextState("dir '$tempDir${separator}dir${separator}<cursor>'")
    },
    powerShellCase(shellPath, "check file with spaces is surrounded with single quotes on insertion") { fixture ->
      val tempDir = createTempDir {
        it.createFile("file with spaces.txt")
        it.createFile("abcde.txt")
        it.createDirectory("dir")
      }

      fixture.type("dir $tempDir/")
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .contains("file with spaces.txt", "abcde.txt", "dir$separator")

      fixture.insertCompletionItem("file with spaces.txt")
      fixture.assertCommandTextState("dir '$tempDir${separator}file with spaces.txt<cursor>'")
    },
    powerShellCase(shellPath, "check files are suggested when there is no command and inserted correctly") { fixture ->
      val tempDir = createTempDir {
        it.createFile("file.txt")
        it.createDirectory("figures")
        it.createDirectory("files")
        it.createDirectory("dir")
        it.createFile(".hidden")
      }

      fixture.type("$tempDir/fi")
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .hasSameElementsAs(listOf("file.txt", "figures$separator", "files$separator"))

      fixture.insertCompletionItem("file.txt")
      fixture.assertCommandTextState("$tempDir${separator}file.txt<cursor>")
    },
    powerShellCase(shellPath, "check files are suggested when there is no command and file path with spaces is inserted correctly") { fixture ->
      val tempDir = createTempDir {
        it.createDirectory("dir with spaces")
        it.createDirectory("director")
        it.createFile("direction.txt")
      }

      fixture.type("$tempDir/di")
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .hasSameElementsAs(listOf("dir with spaces$separator", "director$separator", "direction.txt"))

      fixture.insertCompletionItem("dir with spaces$separator")
      fixture.assertCommandTextState("& '$tempDir${separator}dir with spaces${separator}<cursor>'")
    },
    powerShellCase(shellPath, "check files are suggested after unknown command and inserted correctly") { fixture ->
      val tempDir = createTempDir {
        it.createFile("file.txt")
        it.createDirectory("figures")
        it.createDirectory("files")
        it.createDirectory("dir")
        it.createFile(".hidden")
      }

      fixture.type("some_unknown_command $tempDir/fi")
      fixture.callCompletionPopup()
      assertThat(fixture.getLookupElements().map { it.lookupString })
        .hasSameElementsAs(listOf("file.txt", "figures$separator", "files$separator"))

      fixture.insertCompletionItem("files$separator")
      fixture.assertCommandTextState("some_unknown_command $tempDir${separator}files${separator}<cursor>")
    },
  )

  private fun powerShellCase(
    shellPath: EelPath,
    name: String,
    block: suspend (TerminalCompletionFixture) -> Unit,
  ): DynamicTest = DynamicTest.dynamicTest(name) {
    val disposable = Disposer.newDisposable()
    try {
      doTest(shellPath, disposable, block)
    }
    finally {
      Disposer.dispose(disposable)
    }
  }

  private fun doTest(shellPath: EelPath, parentDisposable: Disposable, block: suspend (TerminalCompletionFixture) -> Unit) {
    timeoutRunBlocking(timeout = 20.seconds, context = Dispatchers.EDT) {
      // Disable PowerShell 7 Inline Completion (gray text)
      val executableName = PathUtil.getFileName(shellPath.toString())
      val envVariables = if (executableName == "pwsh.exe" || executableName == "pwsh") {
        mapOf("JEDITERM_SOURCE" to "Set-PSReadLineOption -PredictionSource None")
      }
      else emptyMap()

      val startupOptions = ShellStartupOptions.Builder()
        .shellCommand(listOf(shellPath.toString()))
        .workingDirectory(eelHolder.eel.userInfo.home.asNioPath().toString())
        .envVariables(envVariables)
        // Use the wide terminal size because ConPTY may insert sudden line breaks when inserting a completion item.
        .initialTermSize(TermSize(300, 30))
        .build()

      val sessionScope = childScope("TerminalSession")
      val session = TerminalSessionTestUtil.startTestTerminalSession(
        project,
        startupOptions,
        isLowLevelSession = false,
        coroutineScope = sessionScope,
      ).session

      val fixtureScope = childScope("TerminalCompletionFixture")
      try {
        doWithCompletionFixture(project, session, fixtureScope) { fixture ->
          fixture.setCompletionOptions(
            showPopupAutomatically = false,
            showingMode = TerminalCommandCompletionShowingMode.ONLY_PARAMETERS,
            parentDisposable = parentDisposable,
          )
          fixture.awaitShellIntegrationFeaturesInitialized()

          block(fixture)
        }
      }
      finally {
        sessionScope.cancel()
      }
    }
  }

  private suspend fun TerminalCompletionFixture.executeCommandAndAwaitNextPrompt(command: String) {
    val shellIntegration = view.shellIntegrationDeferred.await()

    suspendCancellableCoroutine { continuation ->
      val disposable = Disposer.newDisposable()
      continuation.invokeOnCancellation { Disposer.dispose(disposable) }
      shellIntegration.addCommandExecutionListener(disposable, object : TerminalCommandExecutionListener {
        override fun commandFinished(event: TerminalCommandFinishedEvent) {
          Disposer.dispose(disposable)
          continuation.resume(Unit)
        }
      })

      view.createSendTextBuilder()
        .shouldExecute()
        .send(command)
    }

    shellIntegration.outputStatus.first { it == TerminalOutputStatus.TypingCommand }
  }

  private fun createTempDir(populate: (Path) -> Unit): String {
    val nioDir = Files.createTempDirectory(tempRootDir, "ps-completion").toRealPath()
    populate(nioDir)
    return nioDir.asEelPath().toString()
  }
}
