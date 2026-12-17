// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.openapi.application.EDT
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.registerOrReplaceServiceInstance
import com.intellij.util.system.OS
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

@TestApplication
internal class ShShellExecutableTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val tempDir by tempPathFixture()
  private val disposable by disposableFixture()
  private val project get() = projectFixture.get()

  @Test
  fun `the terminal shell gives the default shell of the project environment`(): Unit = timeoutRunBlocking {
    val provider = setTerminalShell(FAKE_DEFAULT_SHELL)

    assertThat(getDefaultShellPath(project)).isEqualTo(EelPath.parse(FAKE_DEFAULT_SHELL, LocalEelDescriptor))
    assertThat(provider.environments).containsExactly(LocalEelDescriptor)
  }

  @Test
  fun `on the EDT, the blocking default shell does not ask the terminal on the EDT`(): Unit = timeoutRunBlocking {
    val provider = setTerminalShell(FAKE_DEFAULT_SHELL)

    val shell = withContext(Dispatchers.EDT) { getDefaultShellPathBlocking(project) }

    assertThat(shell).isEqualTo(EelPath.parse(FAKE_DEFAULT_SHELL, LocalEelDescriptor))
    assertThat(provider.callsOnEdt.get()).describedAs("calls of the terminal shell on the EDT").isZero()
  }

  /** The run configuration producer waits in a read action, and a write action cancels that read action. */
  @Test
  fun `a cancel ends the blocking wait for the default shell at once, also when the lookup does not return`(): Unit = timeoutRunBlocking {
    val provider = setTerminalShell(FAKE_DEFAULT_SHELL)
    val answer = CompletableDeferred<Unit>()
    provider.answer = answer
    try {
      val wait = launch(Dispatchers.Default) { getDefaultShellPathBlocking(project) }
      provider.called.await()

      wait.cancelAndJoin()
    }
    finally {
      answer.complete(Unit)
    }
  }

  @Test
  fun `the terminal shell of the requested name gives its executable`() {
    assumePosix()
    val bash = executable("bash")
    setTerminalShell(bash.toString())

    assertThat(resolve("bash")).isEqualTo(bash.toString())
  }

  @Test
  fun `the PATH gives a shell that is not the terminal shell`() {
    assumePosix()
    setTerminalShell(executable("zsh").toString())

    assertThat(resolve("sh")).endsWith("/sh").doesNotStartWith(tempDir.toString())
  }

  @Test
  fun `a missing terminal shell of the requested name falls back to the PATH`() {
    assumePosix()
    setTerminalShell(tempDir.resolve("bash").toString())

    assertThat(resolve("bash")).endsWith("/bash").doesNotStartWith(tempDir.toString())
  }

  @Test
  fun `a terminal shell that is not executable falls back to the PATH`() {
    assumePosix()
    val bash = Files.createFile(tempDir.resolve("bash"))
    Files.setPosixFilePermissions(bash, PosixFilePermissions.fromString("rw-r--r--"))
    setTerminalShell(bash.toString())

    assertThat(resolve("bash")).endsWith("/bash").doesNotStartWith(tempDir.toString())
  }

  @Test
  fun `an unknown shell gives no executable`() {
    assumePosix()
    assertThat(resolve("no-such-shell-for-the-test")).isNull()
  }

  private fun assumePosix() {
    assumeTrue(OS.CURRENT != OS.Windows, "The test checks POSIX shells")
  }

  private fun resolve(shellName: String): String? = resolveShellExecutableBlocking(project, LocalEelDescriptor, shellName)

  /** The provider gives the executable of the terminal shell. Its own test covers how the terminal settings give it. */
  private fun setTerminalShell(executable: String): FakeDefaultShellPathProvider {
    val provider = FakeDefaultShellPathProvider().apply { shell = executable }
    project.registerOrReplaceServiceInstance(ShDefaultShellPathProvider::class.java, provider, disposable)
    return provider
  }

  private fun executable(name: String): Path {
    val file = Files.createFile(tempDir.resolve(name))
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"))
    return file
  }
}
