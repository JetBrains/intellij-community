// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run.terminal

import com.intellij.openapi.application.readAction
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.eel.provider.localEel
import com.intellij.sh.run.ShDefaultShellPathProvider
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.system.OS
import org.jetbrains.plugins.terminal.settings.TerminalWorkspaceOptionsProvider
import org.jetbrains.plugins.terminal.settings.impl.findDefaultShellCommandLine
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

/** The provider runs in the local environment. A shell that does not exist there gives the default shell of the terminal. */
@TestApplication
internal class ShTerminalShellPathProviderTest {
  private val projectFixture = projectFixture()
  private val tempDir by tempPathFixture()
  private val project get() = projectFixture.get()
  private val terminalOptions get() = TerminalWorkspaceOptionsProvider.getInstance(project)

  private var savedStartingDirectory: Path? = null
  private var savedShellPath: String? = null

  @BeforeEach
  fun saveTerminalShell() {
    runBlockingMaybeCancellable {
      savedStartingDirectory = terminalOptions.startingDirectory
      savedShellPath = terminalOptions.getShellCommandLine()
    }
  }

  @AfterEach
  fun restoreTerminalShell() {
    runBlockingMaybeCancellable { terminalOptions.updateStartOptions(savedStartingDirectory, savedShellPath) }
  }

  @Test
  fun `a shell path without arguments gives the path`(): Unit = timeoutRunBlocking {
    val bash = createExecutable("bash")

    assertShell(bash.toString(), bash.asEelPath())
  }

  @Test
  fun `the startup arguments are cut off`(): Unit = timeoutRunBlocking {
    val bash = createExecutable("bash")

    assertShell("$bash --login -i", bash.asEelPath())
  }

  @Test
  fun `a quoted path with spaces and an argument gives the path`(): Unit = timeoutRunBlocking {
    val bash = createExecutable("Program Files", "bash")

    assertShell("\"$bash\" --login", bash.asEelPath())
  }

  @Test
  fun `the path of an existing file stays whole when it contains spaces`(): Unit = timeoutRunBlocking {
    val bash = createExecutable("Program Files", "bash")

    assertShell(bash.toString(), bash.asEelPath())
  }

  @Test
  fun `an unquoted path with spaces that is not a file gives the default shell`(): Unit = timeoutRunBlocking {
    assertShell(tempDir.resolve("Program Files").resolve("bash").toString(), defaultShell())
  }

  @Test
  fun `a missing file gives the default shell`(): Unit = timeoutRunBlocking {
    assertShell(tempDir.resolve("bash").toString(), defaultShell())
  }

  @Test
  fun `a file that is not executable gives the default shell`(): Unit = timeoutRunBlocking {
    assumeTrue(OS.CURRENT != OS.Windows, "The test sets POSIX permissions")
    val bash = createExecutable("bash")
    Files.setPosixFilePermissions(bash, PosixFilePermissions.fromString("rw-r--r--"))

    assertShell(bash.toString(), defaultShell())
  }

  @Test
  fun `a directory gives the default shell`(): Unit = timeoutRunBlocking {
    assertShell(tempDir.toString(), defaultShell())
  }

  @Test
  fun `a relative path gives the default shell`(): Unit = timeoutRunBlocking {
    assertShell("bin/bash", defaultShell())
  }

  @Test
  fun `a command name on the PATH gives its path`(): Unit = timeoutRunBlocking {
    val name = if (OS.CURRENT == OS.Windows) "cmd.exe" else "sh"
    terminalOptions.updateStartOptions(terminalOptions.startingDirectory, name)

    val shell = checkNotNull(provider().getDefaultShellPath(LocalEelDescriptor)) { "The PATH must give $name" }

    assertEquals(name, shell.fileName.lowercase())
  }

  @Test
  fun `a command name that is not on the PATH gives the default shell`(): Unit = timeoutRunBlocking {
    assertShell("no-such-shell-for-the-test", defaultShell())
  }

  @Test
  fun `a Windows program gives the default shell in a POSIX environment`(): Unit = timeoutRunBlocking {
    assumeTrue(OS.CURRENT != OS.Windows, "The local environment must be POSIX")
    val powershell = createExecutable("powershell.exe")

    assertShell(powershell.toString(), defaultShell())
  }

  /** The producer of the run configurations asks for the default shell in a read action. */
  @Test
  fun `in a read action, the provider gives the shell without the default Start directory`(): Unit = timeoutRunBlocking {
    val bash = createExecutable("bash")
    terminalOptions.updateStartOptions(null, bash.toString())

    val shell = readAction { runBlockingMaybeCancellable { provider().getDefaultShellPath(LocalEelDescriptor) } }

    assertEquals(bash.asEelPath(), shell)
  }

  private suspend fun assertShell(shellCommandLine: String, expected: EelPath) {
    terminalOptions.updateStartOptions(terminalOptions.startingDirectory, shellCommandLine)

    assertEquals(expected, provider().getDefaultShellPath(LocalEelDescriptor))
  }

  private fun provider(): ShDefaultShellPathProvider {
    val provider = project.getService(ShDefaultShellPathProvider::class.java)
    assertNotNull(provider, "The Shell Script plugin registers the provider of the terminal shell")
    return provider
  }

  /** The default shell of the terminal. A command name, such as `powershell.exe`, becomes its file on the `PATH`. */
  private suspend fun defaultShell(): EelPath {
    val defaultShell = findDefaultShellCommandLine(LocalEelDescriptor)
    return EelPath.parseOrNull(defaultShell, LocalEelDescriptor) ?: localEel.exec.findExeFilesInPath(defaultShell).first()
  }

  private fun createExecutable(vararg names: String): Path {
    val file = names.fold(tempDir) { path, name -> path.resolve(name) }
    Files.createDirectories(file.parent)
    Files.createFile(file)
    if (OS.CURRENT != OS.Windows) {
      Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"))
    }
    return file
  }
}
