// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.env.tests.uv

import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.python.community.execService.BinOnEel
import com.intellij.python.pytools.backend.PyExecutable
import com.intellij.python.pytools.backend.PyTool
import com.intellij.python.pytools.backend.getCustomExecutablePath
import com.intellij.python.pytools.backend.runtime.toolExecutableWithBaseArgs
import com.intellij.python.pytools.backend.setCustomExecutablePath
import com.intellij.python.uv.backend.UVX_EXECUTABLE
import com.intellij.python.uv.backend.UvPyTool
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.jetbrains.python.Result
import com.jetbrains.python.packaging.PyPackageName
import com.jetbrains.python.sdk.ModuleOrProject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createFile
import kotlin.io.path.deleteExisting

/**
 * A tool that resolves nowhere else runs through uvx. When uvx is missing, the tool runs through `uv tool run`, which
 * is the same command. A uv from a package manager can come without uvx (PY-94598).
 *
 * The custom paths of uv and uvx control what the lookup finds. A custom path whose file is gone makes the executable
 * absent, and the lookup does not search for it elsewhere.
 */
@TestApplication
class UvToolRunFallbackTest {
  private val tempDir = tempPathFixture()
  private val projectFixture = projectFixture(tempDir, openAfterCreation = true)

  /** A tool that exists only for this test, so that no interpreter, custom path or `PATH` entry resolves it. */
  private val tool = object : PyTool {
    override val packageName: PyPackageName = PyPackageName.from("pytest-uv-fallback-probe")
  }

  @Test
  fun `the tool runs through uvx when uvx is found`(): Unit = timeoutRunBlocking {
    val uvx = createExecutable("uvx")
    val uv = createExecutable("uv")

    val (binary, args) = withCustomPaths(uvx = uvx, uv = uv) { resolve(executableName = "probe-server") }

    assertThat(binary.path).isEqualTo(uvx)
    assertThat(args).containsExactly("--from", "pytest-uv-fallback-probe", "probe-server")
  }

  @Test
  fun `the tool runs through uv tool run when uvx is missing`(): Unit = timeoutRunBlocking {
    val uv = createExecutable("uv")

    val (binary, args) = withCustomPaths(uvx = goneFile("uvx"), uv = uv) { resolve(executableName = "probe-server") }

    assertThat(binary.path).isEqualTo(uv)
    assertThat(args).containsExactly("tool", "run", "--from", "pytest-uv-fallback-probe", "probe-server")
  }

  @Test
  fun `the tool of the same name as its package needs no from argument`(): Unit = timeoutRunBlocking {
    val uv = createExecutable("uv")

    val (binary, args) = withCustomPaths(uvx = goneFile("uvx"), uv = uv) {
      resolve(executableName = tool.packageName.name)
    }

    assertThat(binary.path).isEqualTo(uv)
    assertThat(args).containsExactly("tool", "run", "pytest-uv-fallback-probe")
  }

  @Test
  fun `the lookup fails when uvx and uv are missing`(): Unit = timeoutRunBlocking {
    val result = withCustomPaths(uvx = goneFile("uvx"), uv = goneFile("uv")) {
      ModuleOrProject.ProjectOnly(projectFixture.get()).toolExecutableWithBaseArgs(tool, "probe-server")
    }

    assertThat(result).isInstanceOf(Result.Failure::class.java)
  }

  private suspend fun resolve(executableName: String): Pair<BinOnEel, List<String>> {
    val result = ModuleOrProject.ProjectOnly(projectFixture.get()).toolExecutableWithBaseArgs(tool, executableName)
    val (binary, args) = (result as Result.Success).result
    return (binary as BinOnEel) to args
  }

  /**
   * Runs [action] with [uvx] and [uv] as the custom paths of uv's two commands, then restores the old ones. The store
   * is application-wide.
   */
  private suspend fun <T> withCustomPaths(uvx: Path, uv: Path, action: suspend () -> T): T {
    val eelDescriptor = projectFixture.get().getEelDescriptor()
    val uvTool = UvPyTool.getInstance()
    val pins: Map<PyExecutable, Path> = mapOf(
      uvTool to uv,
      uvTool.executables.single { it.fusId.value == UVX_EXECUTABLE } to uvx,
    )
    val previous = pins.keys.associateWith { it.getCustomExecutablePath(eelDescriptor) }
    pins.forEach { (executable, path) -> executable.setCustomExecutablePath(eelDescriptor, path) }
    try {
      return action()
    }
    finally {
      previous.forEach { (executable, path) -> executable.setCustomExecutablePath(eelDescriptor, path) }
    }
  }

  /**
   * A file that the lookup accepts as an executable. The executable bit is only meaningful on POSIX. Windows has no
   * such view, and reports a regular file as executable already.
   */
  private fun createExecutable(name: String): Path = tempDir.get().resolve(name).createFile().also { file ->
    Files.getFileAttributeView(file, PosixFileAttributeView::class.java)
      ?.setPermissions(PosixFilePermissions.fromString("rwxr-xr-x"))
  }

  /** A path whose file is gone. */
  private fun goneFile(name: String): Path = createExecutable(name).also { it.deleteExisting() }
}
