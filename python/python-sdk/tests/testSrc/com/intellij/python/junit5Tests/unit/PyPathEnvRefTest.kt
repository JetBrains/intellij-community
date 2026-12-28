// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit

import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.sdk.add.v2.toFileSystem
import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.EelUserInfo
import com.intellij.platform.eel.EelUserPosixInfo
import com.intellij.platform.eel.EelUserWindowsInfo
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.eel.provider.localEel
import com.intellij.python.sdk.backend.portablePathEnvRef
import com.intellij.python.sdk.backend.portableTargetEnvRef
import com.intellij.python.sdk.backend.resolveTargetHomeEnvRef
import com.intellij.python.sdk.backend.resolveHomeEnvRef
import kotlin.io.path.invariantSeparatorsPathString
import kotlinx.coroutines.runBlocking
import kotlin.io.path.createFile
import kotlin.io.path.createDirectories
import org.junit.jupiter.api.Assertions.assertNull
import com.intellij.openapi.util.SystemInfo
import com.intellij.python.sdk.common.PyEnvRef
import com.intellij.python.sdk.backend.fileName
import com.intellij.python.sdk.backend.pathEnvRef
import com.intellij.python.sdk.backend.resolvePythonHome
import com.intellij.python.sdk.backend.venvHomeOf
import com.jetbrains.python.sdk.add.v2.PathHolder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** The env ref of an environment that its manager names by its Python binary, and how it resolves. */
@TestApplication
class PyPathEnvRefTest {
  @TempDir
  lateinit var root: Path

  private val projectDir: Path get() = root.resolve("app")

  /** [com.jetbrains.python.sdk.add.v2.FileSystem.resolveEnvRef] on the local machine. */
  private fun resolveEnvRef(envRef: PyEnvRef): Path? = runBlocking { localEel.toFileSystem().resolveEnvRef(projectDir, envRef)?.path }

  @Test
  fun `a binary inside the project gives its home, relative to the project`() {
    assertEquals(PyEnvRef(".venv"), pathEnvRef(PathHolder.Eel(projectDir.resolve(".venv/bin/python")), projectDir))
    assertEquals(PyEnvRef("sub/env"), pathEnvRef(PathHolder.Eel(projectDir.resolve("sub/env/bin/python")), projectDir))
  }

  @Test
  fun `a virtual environment beside the project gives its root, relative to the project`() {
    val home = root.resolve("other/.venv")
    assertEquals(PyEnvRef("../other/.venv"), pathEnvRef(PathHolder.Eel(home.resolve("bin/python")), projectDir, home))
    assertEquals(PyEnvRef("../.venv"), pathEnvRef(PathHolder.Eel(root.resolve(".venv/bin/python")), projectDir, root.resolve(".venv")))
  }

  @Test
  fun `a virtual environment without a project gives its absolute root`() {
    val home = root.resolve("other/.venv")
    assertEquals(PyEnvRef(home.toString()), pathEnvRef(PathHolder.Eel(home.resolve("bin/python")), projectDir = null, pythonHome = home))
  }

  @Test
  fun `the root of a virtual environment is the folder that has its standard binary and pyvenv cfg`() {
    val home = root.resolve("other/.venv")
    val binary = venv(home)
    home.resolve("pyvenv.cfg").createFile()

    assertEquals(home, venvHomeOf(binary))
  }

  @Test
  fun `a binary without pyvenv cfg has no virtual environment root`() {
    // The layout of a system interpreter, such as /usr/bin/python, which has no pyvenv.cfg in /usr.
    assertNull(venvHomeOf(venv(root.resolve("usr"))))
  }

  @Test
  fun `a binary that the user chose has no virtual environment root`() {
    val home = root.resolve("other/.venv")
    venv(home)
    home.resolve("pyvenv.cfg").createFile()
    val chosen = (if (SystemInfo.isWindows) home.resolve("Scripts/python3.12.exe") else home.resolve("bin/python3.12")).createFile()

    assertNull(venvHomeOf(chosen))
  }

  @Test
  fun `an absolute root of a virtual environment resolves to its binary`() {
    val home = root.resolve("other/.venv")
    val binary = venv(home)
    assertEquals(binary, resolveEnvRef(PyEnvRef(home.toString())))
  }

  @Test
  fun `a binary outside the project is absolute`() {
    val outside = root.resolve("other/.venv/bin/python")
    assertEquals(PyEnvRef(outside.toString()), pathEnvRef(PathHolder.Eel(outside), projectDir))
    assertEquals(PyEnvRef(outside.toString()), pathEnvRef(PathHolder.Eel(outside), projectDir = null))
  }

  @Test
  fun `a target binary is absolute`() {
    assertEquals(PyEnvRef("/srv/app/.venv/bin/python"), pathEnvRef(PathHolder.Target("/srv/app/.venv/bin/python"), projectDir))
  }

  @Test
  fun `a relative env ref resolves to the binary of its home`() {
    val binary = venv(projectDir.resolve(".venv"))
    assertEquals(binary, resolveEnvRef(PyEnvRef(".venv")))
    val outsideBinary = venv(root.resolve("other/.venv"))
    assertEquals(outsideBinary, resolveEnvRef(PyEnvRef("../other/.venv")))
  }

  @Test
  fun `an absolute env ref is the binary`() {
    val absolute = root.resolve("other/.venv/bin/python")
    assertEquals(absolute, resolveEnvRef(PyEnvRef(absolute.toString())))
  }

  @Test
  fun `a relative env ref without an interpreter resolves to nothing`() {
    assertNull(resolveEnvRef(PyEnvRef(".venv")))
  }

  @Test
  fun `an env ref round-trips`() {
    val binary = venv(projectDir.resolve("venv"))
    assertEquals(binary, resolveEnvRef(pathEnvRef(PathHolder.Eel(binary), projectDir)))
  }

  /** Creates a venv layout in [home] for the current OS, and returns its Python binary. */
  private fun venv(home: Path): Path {
    val binary = if (SystemInfo.isWindows) home.resolve("Scripts/python.exe") else home.resolve("bin/python")
    binary.parent.createDirectories()
    return binary.createFile()
  }

  @Test
  fun `a virtual environment near the project is relative to the project`() {
    val project = root.resolve("me/work/app")
    val userHome = root.resolve("me")

    assertEquals(PyEnvRef(".venv"), portable(venvWithConfig(project.resolve(".venv")), project, userHome))
    assertEquals(PyEnvRef("../.venv"), portable(venvWithConfig(root.resolve("me/work/.venv")), project, userHome))
  }

  @Test
  fun `an environment elsewhere under the user home is relative to the user home`() {
    val userHome = root.resolve("me")
    val binary = venvWithConfig(userHome.resolve(".virtualenvs/app"))

    assertEquals(PyEnvRef("~/.virtualenvs/app"), portable(binary, userHome.resolve("work/app"), userHome))
    assertEquals(PyEnvRef("~/.virtualenvs/app"), portable(binary, root.resolve("data/app"), userHome))
    // No virtual environment, so its binary names it.
    val system = venv(userHome.resolve(".pyenv/versions/3.12"))
    assertEquals(PyEnvRef("~/" + userHome.relativize(system).invariantSeparatorsPathString), portable(system, userHome.resolve("work/app"), userHome))
  }

  @Test
  fun `any other environment is absolute, with slashes`() {
    val userHome = root.resolve("me")
    val system = venv(root.resolve("usr"))
    assertEquals(PyEnvRef(system.invariantSeparatorsPathString), portable(system, userHome.resolve("work/app"), userHome))
    // The project is under the user home and the environment is not, so no relative path between them is stable.
    val outside = venvWithConfig(root.resolve("opt/venvs/app"))
    assertEquals(PyEnvRef(outside.invariantSeparatorsPathString), portable(outside, userHome.resolve("work/app"), userHome))
  }

  @Test
  fun `each form of an env ref resolves to the binary, also for another user`() {
    for (user in listOf("ivan", "foo-bar")) {
      val userHome = root.resolve(user)
      val project = userHome.resolve("work/app")
      val binary = venvWithConfig(userHome.resolve(".virtualenvs/app"))
      val fileSystem = eelOf(userHome).toFileSystem()

      val stored = runBlocking { fileSystem.portableEnvRef(project, PyEnvRef(binary.toString())) }

      assertEquals(PyEnvRef("~/.virtualenvs/app"), stored)
      assertEquals(binary, runBlocking { fileSystem.resolveEnvRef(project, stored) }?.path)
      assertEquals(stored, runBlocking { fileSystem.portableEnvRef(project, PyEnvRef("../../.virtualenvs/app")) })
      assertEquals(stored, runBlocking { fileSystem.portableEnvRef(project, stored) })
    }
  }

  @Test
  fun `an env ref relative to the user home names no home of the project`() {
    assertNull(resolveHomeEnvRef(projectDir, PyEnvRef("~/.virtualenvs/app")))
  }

  @Test
  fun `a target environment under the user home is relative to it`() {
    for ((binary, stored) in listOf(
      "/home/me/.virtualenvs/app/bin/python" to "~/.virtualenvs/app",
      "/home/me/.virtualenvs/app/bin/python3.12" to "~/.virtualenvs/app/bin/python3.12",
      "/home/me/bin/python" to "~/bin/python",
      "/home/me/bin/env/bin/python" to "~/bin/env/bin/python",
      "/home/me2/env/bin/python" to "/home/me2/env/bin/python",
      "/usr/bin/python3" to "/usr/bin/python3",
    )) {
      val envRef = portableTargetEnvRef(binary, "/home/me")
      assertEquals(PyEnvRef(stored), envRef)
      if (stored.startsWith("~/")) assertEquals(binary, resolveTargetHomeEnvRef(envRef, "/home/me/"))
    }
    assertEquals("/home/foo-bar/.virtualenvs/app/bin/python", resolveTargetHomeEnvRef(PyEnvRef("~/.virtualenvs/app"), "/home/foo-bar"))
  }

  private fun portable(path: Path, projectDir: Path, userHome: Path): PyEnvRef = portablePathEnvRef(path, projectDir, userHome)

  private fun venvWithConfig(home: Path): Path = venv(home).also { home.resolve("pyvenv.cfg").createFile() }

  /** The local machine with another home directory of the user. */
  private fun eelOf(userHome: Path): EelApi = object : EelApi by localEel {
    override val userInfo: EelUserInfo = when (val info = localEel.userInfo) {
      is EelUserPosixInfo -> object : EelUserPosixInfo by info {
        override val home: EelPath = userHome.asEelPath()
      }
      is EelUserWindowsInfo -> object : EelUserWindowsInfo by info {
        override val home: EelPath = userHome.asEelPath()
      }
    }
  }

  @Test
  fun `the Python home of a target binary is its env folder`() {
    val home = PathHolder.Target("/srv/app/.venv/bin/python").resolvePythonHome()
    assertEquals(PathHolder.Target("/srv/app/.venv"), home)
    assertEquals(".venv", home.fileName)
  }

  @Test
  fun `the Python home of a local binary is its env folder`() {
    val home = PathHolder.Eel(projectDir.resolve("venv/bin/python")).resolvePythonHome()
    assertEquals(PathHolder.Eel(projectDir.resolve("venv")), home)
    assertEquals("venv", home.fileName)
  }
}
