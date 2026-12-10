// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.registerOrReplaceServiceInstance
import com.intellij.util.system.OS
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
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

  @BeforeEach
  fun posixOnly() {
    assumeTrue(OS.CURRENT != OS.Windows, "The test makes POSIX executables")
  }

  @Test
  fun `the terminal shell of the requested name gives its executable`() {
    val bash = executable("bash")
    setTerminalShell(bash.toString())

    assertThat(resolve("bash")).isEqualTo(bash.toString())
  }

  @Test
  fun `the PATH gives a shell that is not the terminal shell`() {
    setTerminalShell(executable("zsh").toString())

    assertThat(resolve("sh")).endsWith("/sh").doesNotStartWith(tempDir.toString())
  }

  @Test
  fun `a terminal shell without an executable falls back to the PATH`() {
    setTerminalShell(null)

    assertThat(resolve("bash")).endsWith("/bash").doesNotStartWith(tempDir.toString())
  }

  @Test
  fun `a missing terminal shell of the requested name falls back to the PATH`() {
    setTerminalShell(tempDir.resolve("bash").toString())

    assertThat(resolve("bash")).endsWith("/bash").doesNotStartWith(tempDir.toString())
  }

  @Test
  fun `a terminal shell that is not executable falls back to the PATH`() {
    val bash = Files.createFile(tempDir.resolve("bash"))
    Files.setPosixFilePermissions(bash, PosixFilePermissions.fromString("rw-r--r--"))
    setTerminalShell(bash.toString())

    assertThat(resolve("bash")).endsWith("/bash").doesNotStartWith(tempDir.toString())
  }

  @Test
  fun `an unknown shell gives no executable`() {
    assertThat(resolve("no-such-shell-for-the-test")).isNull()
  }

  private fun resolve(shellName: String): String? = resolveShellExecutableBlocking(project, LocalEelDescriptor, shellName)

  /** The provider gives the executable of the terminal shell. Its own test covers how the terminal settings give it. */
  private fun setTerminalShell(executable: String?) {
    @Suppress("DEPRECATION")
    val provider = object : ShDefaultShellPathProvider {
      override fun getDefaultShell(): String = executable.orEmpty()

      override fun getDefaultShellExecutable(): String? = executable
    }
    project.registerOrReplaceServiceInstance(ShDefaultShellPathProvider::class.java, provider, disposable)
  }

  private fun executable(name: String): Path {
    val file = Files.createFile(tempDir.resolve(name))
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"))
    return file
  }
}
