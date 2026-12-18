// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run.terminal

import com.intellij.openapi.application.readAction
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.sh.run.ShDefaultShellPathProvider
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.jetbrains.plugins.terminal.settings.TerminalWorkspaceOptionsProvider
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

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
  fun `a shell path without arguments gives the path`() {
    assertExecutable("/bin/bash", "/bin/bash")
  }

  @Test
  fun `the startup arguments are cut off`() {
    assertExecutable("/bin/bash --login -i", "/bin/bash")
  }

  @Test
  fun `a quoted path with spaces and an argument gives the path`() {
    assertExecutable("\"C:\\Program Files\\Git\\bin\\bash.exe\" --login", "C:\\Program Files\\Git\\bin\\bash.exe")
  }

  @Test
  fun `the path of an existing file stays whole when it contains spaces`() {
    val bash = Files.createFile(Files.createDirectories(tempDir.resolve("Program Files")).resolve("bash")).toString()

    assertExecutable(bash, bash)
  }

  @Test
  fun `an unquoted path with spaces that is not a file is cut at the first space`() {
    assertExecutable("C:\\Program Files\\Git\\bin\\bash.exe", "C:\\Program")
  }

  /** The producer of the run configurations asks for the default shell in a read action. */
  @Test
  fun `in a read action, the provider gives the shell without the default Start directory`(): Unit = timeoutRunBlocking {
    terminalOptions.updateStartOptions(null, "/bin/bash")

    val shell = readAction { provider().defaultShell }

    assertEquals("/bin/bash", shell)
  }

  private fun assertExecutable(shellPath: String, expected: String) {
    runBlockingMaybeCancellable { terminalOptions.updateStartOptions(terminalOptions.startingDirectory, shellPath) }
    assertEquals(expected, provider().defaultShellExecutable)
  }

  private fun provider(): ShDefaultShellPathProvider {
    val provider = project.getService(ShDefaultShellPathProvider::class.java)
    assertNotNull(provider, "The Shell Script plugin registers the provider of the terminal shell")
    return provider
  }
}
