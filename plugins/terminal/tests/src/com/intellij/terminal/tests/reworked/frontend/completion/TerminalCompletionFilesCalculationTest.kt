// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.frontend.completion

import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.fs.separator
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.completion.spec.ShellFileInfo
import com.intellij.terminal.completion.spec.ShellFileInfo.Type.DIRECTORY
import com.intellij.terminal.completion.spec.ShellFileInfo.Type.FILE
import com.intellij.terminal.frontend.view.completion.ShellCommandExecutorReworked
import com.intellij.terminal.tests.eel.TerminalTestApplicationWithEel
import com.intellij.terminal.tests.reworked.frontend.completion.TerminalCompletionFixture.Companion.doWithCompletionFixture
import com.intellij.terminal.tests.reworked.util.EchoingTerminalSession
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.utils.io.createDirectory
import com.intellij.testFramework.utils.io.createFile
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.plugins.terminal.block.completion.TerminalCommandCompletionShowingMode
import org.jetbrains.plugins.terminal.block.completion.spec.EEL_DESCRIPTOR_KEY
import org.jetbrains.plugins.terminal.block.completion.spec.IS_REWORKED_KEY
import org.jetbrains.plugins.terminal.block.completion.spec.ShellFileSystemSupport
import org.jetbrains.plugins.terminal.block.completion.spec.getChildFiles
import org.jetbrains.plugins.terminal.block.completion.spec.impl.ShellDataGeneratorProcessExecutorImpl
import org.jetbrains.plugins.terminal.block.completion.spec.impl.ShellFileSystemSupportImpl
import org.jetbrains.plugins.terminal.block.completion.spec.impl.ShellRuntimeContextImpl
import org.jetbrains.plugins.terminal.session.impl.TerminalStartupOptionsImpl
import org.jetbrains.plugins.terminal.startup.TerminalProcessType
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.deleteIfExists
import kotlin.io.path.name

/**
 * Tests [org.jetbrains.plugins.terminal.block.completion.spec.getChildFiles] in the Reworked Terminal across Eel environments.
 */
@TerminalTestApplicationWithEel
@ParameterizedClass
internal class TerminalCompletionFilesCalculationTest(private val eelHolder: EelHolder) {
  private val project: Project by projectFixture()
  private val tempDir: Path by tempPathFixture()

  private val separator: Char
    get() = eelHolder.eel.fs.separator

  @Test
  fun `get child files by absolute path`() {
    val root = createTempDirStructure().asEelPath().toString()
    val actualFiles = getChildFiles(root, root)
    val expectedFiles = listOf(
      fileInfo("file1.txt", FILE),
      fileInfo(".file2", FILE),
      fileInfo("file with spaces", FILE),
      fileInfo("dir1", DIRECTORY),
      fileInfo("dir with spaces", DIRECTORY),
      fileInfo("dir2", DIRECTORY),
    )

    assertThat(actualFiles).hasSameElementsAs(expectedFiles)
  }

  @Test
  fun `get child files by relative path`() {
    val root = createTempDirStructure().asEelPath().toString()
    val actualFiles = getChildFiles(root, "")
    val expectedFiles = listOf(
      fileInfo("file1.txt", FILE),
      fileInfo(".file2", FILE),
      fileInfo("file with spaces", FILE),
      fileInfo("dir1", DIRECTORY),
      fileInfo("dir with spaces", DIRECTORY),
      fileInfo("dir2", DIRECTORY),
    )

    assertThat(actualFiles).hasSameElementsAs(expectedFiles)
  }

  @Test
  fun `get child files from nested dir by a relative path`() {
    val root = createTempDirStructure().asEelPath().toString()
    val actualFiles = getChildFiles(root, "dir2")
    val expectedFiles = listOf(
      fileInfo("nestedFile1.txt", FILE),
      fileInfo(".nestedFile2", FILE),
      fileInfo("nestedFile with spaces", FILE),
      fileInfo("nestedDir", DIRECTORY),
    )

    assertThat(actualFiles).hasSameElementsAs(expectedFiles)
  }

  @Test
  fun `get child files from nested dir by a relative path with trailing path separator`() {
    val root = createTempDirStructure().asEelPath().toString()
    val actualFiles = getChildFiles(root, "dir2$separator")
    val expectedFiles = listOf(
      fileInfo("nestedFile1.txt", FILE),
      fileInfo(".nestedFile2", FILE),
      fileInfo("nestedFile with spaces", FILE),
      fileInfo("nestedDir", DIRECTORY),
    )

    assertThat(actualFiles).hasSameElementsAs(expectedFiles)
  }

  @Test
  fun `get child files from home related path`() {
    withTempFileInUserHome { tempFile ->
      val actualFiles = getChildFiles(tempDir.asEelPath().toString(), "~")
      assertThat(actualFiles).contains(fileInfo(tempFile.name, FILE))
    }
  }

  @Test
  fun `get child files from home related path with trailing path separator`() {
    withTempFileInUserHome { tempFile ->
      val actualFiles = getChildFiles(tempDir.asEelPath().toString(), "~$separator")
      assertThat(actualFiles).contains(fileInfo(tempFile.name, FILE))
    }
  }

  @Test
  fun `resolve paths using target POSIX EelDescriptor regardless of host OS`() {
    val posixDescriptor = testEelDescriptor(EelOsFamily.Posix)
    assertThat(resolveRequestedDirectory("/tmp/wsl-repo", "", posixDescriptor)).isEqualTo("/tmp/wsl-repo")
    assertThat(resolveRequestedDirectory("/tmp/wsl-repo", "dir2/sub/", posixDescriptor)).isEqualTo("/tmp/wsl-repo/dir2/sub")
    assertThat(resolveRequestedDirectory("/tmp/wsl-repo", "../other", posixDescriptor)).isEqualTo("/tmp/other")
    assertThat(resolveRequestedDirectory("/tmp/wsl-repo", "/var/log", posixDescriptor)).isEqualTo("/var/log")
    assertThat(resolveRequestedDirectory("", "", posixDescriptor)).isEqualTo("")
    assertThat(resolveRequestedDirectory("", "someDir/", posixDescriptor)).isEqualTo("someDir")
    assertThat(resolveRequestedDirectory("relBase", "dir2/sub/", posixDescriptor)).isEqualTo("relBase/dir2/sub")
  }

  @Test
  fun `resolve paths using target Windows EelDescriptor regardless of host OS`() {
    val windowsDescriptor = testEelDescriptor(EelOsFamily.Windows)
    assertThat(resolveRequestedDirectory("C:\\Users\\test\\repo", "", windowsDescriptor)).isEqualTo("C:\\Users\\test\\repo")
    assertThat(resolveRequestedDirectory("C:\\Users\\test\\repo", "dir2\\sub\\", windowsDescriptor)).isEqualTo("C:\\Users\\test\\repo\\dir2\\sub")
    assertThat(resolveRequestedDirectory("C:\\Users\\test\\repo", "..\\other", windowsDescriptor)).isEqualTo("C:\\Users\\test\\other")
    assertThat(resolveRequestedDirectory("C:\\Users\\test\\repo", "D:\\logs", windowsDescriptor)).isEqualTo("D:\\logs")
    assertThat(resolveRequestedDirectory("", "", windowsDescriptor)).isEqualTo("")
    assertThat(resolveRequestedDirectory("", "someDir\\", windowsDescriptor)).isEqualTo("someDir")
    assertThat(resolveRequestedDirectory("relBase", "dir2\\sub\\", windowsDescriptor)).isEqualTo("relBase\\dir2\\sub")
  }

  @Test
  fun `get child files throws without EelDescriptor in reworked terminal`() {
    val processExecutor = ShellDataGeneratorProcessExecutorImpl(LocalEelDescriptor, baseEnvVariables = emptyMap())
    val context = ShellRuntimeContextImpl(
      currentDirectory = "",
      envVariables = emptyMap(),
      commandTokens = listOf(""),
      definedShellName = null,
      generatorCommandsRunner = ShellCommandExecutorReworked(processExecutor),
      generatorProcessExecutor = processExecutor,
      fileSystemSupport = ShellFileSystemSupportImpl(LocalEelDescriptor),
    )
    context.putUserData(IS_REWORKED_KEY, true)

    assertThatThrownBy {
      timeoutRunBlocking {
        context.getChildFiles("")
      }
    }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessageContaining("No EelDescriptor")
  }

  @Test
  fun `reworked terminal popup lists child directories of session Eel environment`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val root = createTempDirStructure().asEelPath().toString()
    val disposable = Disposer.newDisposable()
    try {
      val fixtureScope = childScope("TerminalCompletionFixture")
      val startupOptions = TerminalStartupOptionsImpl(
        shellCommand = listOf("/bin/zsh", "--login", "-i"),
        workingDirectory = root,
        envVariables = emptyMap(),
        processType = TerminalProcessType.SHELL,
        pid = null,
      )
      val session = EchoingTerminalSession(
        startupOptions,
        fixtureScope.childScope("EchoingTerminalSession"),
        eelDescriptor = eelHolder.eel.descriptor,
      )
      doWithCompletionFixture(project, session, fixtureScope) { fixture ->
        fixture.setCompletionOptions(
          showPopupAutomatically = false,
          showingMode = TerminalCommandCompletionShowingMode.ONLY_PARAMETERS,
          parentDisposable = disposable,
        )
        fixture.awaitShellIntegrationFeaturesInitialized()
        fixture.type("cd $root$separator")
        fixture.callCompletionPopup()
        assertThat(fixture.getLookupElements().map { it.lookupString })
          .containsExactlyInAnyOrder("dir1$separator", "dir with spaces$separator", "dir2$separator")
      }
    }
    finally {
      Disposer.dispose(disposable)
    }
  }

  private fun getChildFiles(currentDirectory: String, path: String): List<ShellFileInfo> = timeoutRunBlocking {
    val eelDescriptor = eelHolder.eel.descriptor
    val processExecutor = ShellDataGeneratorProcessExecutorImpl(eelDescriptor, baseEnvVariables = emptyMap())
    val context = ShellRuntimeContextImpl(
      currentDirectory = currentDirectory,
      envVariables = emptyMap(),
      commandTokens = listOf(path),
      definedShellName = null,
      generatorCommandsRunner = ShellCommandExecutorReworked(processExecutor),
      generatorProcessExecutor = processExecutor,
      fileSystemSupport = ShellFileSystemSupportImpl(eelDescriptor),
    )
    context.putUserData(IS_REWORKED_KEY, true)
    context.putUserData(EEL_DESCRIPTOR_KEY, eelDescriptor)
    context.getChildFiles(path)
  }

  private fun resolveRequestedDirectory(currentDirectory: String, path: String, descriptor: EelDescriptor): String? = timeoutRunBlocking {
    var requestedPath: String? = null
    val fileSystemSupport = object : ShellFileSystemSupport {
      override suspend fun listDirectoryFiles(path: String): List<ShellFileInfo> {
        requestedPath = path
        return emptyList()
      }
    }
    val processExecutor = ShellDataGeneratorProcessExecutorImpl(LocalEelDescriptor, baseEnvVariables = emptyMap())
    val context = ShellRuntimeContextImpl(
      currentDirectory = currentDirectory,
      envVariables = emptyMap(),
      commandTokens = listOf(path),
      definedShellName = null,
      generatorCommandsRunner = ShellCommandExecutorReworked(processExecutor),
      generatorProcessExecutor = processExecutor,
      fileSystemSupport = fileSystemSupport,
    )
    context.putUserData(IS_REWORKED_KEY, true)
    context.putUserData(EEL_DESCRIPTOR_KEY, descriptor)
    context.getChildFiles(path)
    requestedPath
  }

  private fun testEelDescriptor(osFamily: EelOsFamily): EelDescriptor = object : EelDescriptor {
    override val name: String = "test-$osFamily"
    override val osFamily: EelOsFamily = osFamily
  }

  private fun createTempDirStructure(): Path {
    val root = Files.createTempDirectory(tempDir, "terminal-completion")
    return root.apply {
      createFile("file1.txt")
      createFile(".file2")
      createFile("file with spaces")
      createDirectory("dir1")
      createDirectory("dir with spaces")
      createDirectory("dir2").apply {
        createFile("nestedFile1.txt")
        createFile(".nestedFile2")
        createFile("nestedFile with spaces")
        createDirectory("nestedDir")
      }
    }
  }

  private inline fun withTempFileInUserHome(block: (Path) -> Unit) {
    val userHome = eelHolder.eel.userInfo.home.asNioPath()
    Files.createDirectories(userHome)
    val tempFile = Files.createTempFile(userHome, "terminal-completion-test-file-", "")
    try {
      block(tempFile)
    }
    finally {
      tempFile.deleteIfExists()
    }
  }

  private fun fileInfo(name: String, type: ShellFileInfo.Type): ShellFileInfo {
    return ShellFileInfo.create(name, type)
  }
}
