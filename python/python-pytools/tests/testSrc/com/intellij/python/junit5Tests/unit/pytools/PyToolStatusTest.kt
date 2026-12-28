// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.pytools

import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.python.pytools.backend.PyTool
import com.intellij.python.pytools.backend.PyToolProbeCache
import com.intellij.python.pytools.backend.PyToolStatus
import com.intellij.python.pytools.backend.Version
import com.intellij.python.pytools.backend.setCustomExecutablePath
import com.intellij.python.pytools.backend.statusOn
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.packaging.PyPackageName
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.writeText

/** The status of a tool tells a broken executable from a missing one and from one that gives no answer. */
@DisabledOnOs(OS.WINDOWS, disabledReason = "The tool is a shell script")
@TestApplication
internal class PyToolStatusTest {
  @TempDir
  private lateinit var dir: Path

  private val tool = object : PyTool {
    override val packageName: PyPackageName = PyPackageName.from("py-tool-status-test")
  }

  private val executable get() = dir.resolve("tool")

  /** One line for each run of the tool. */
  private val runs: Int get() = dir.resolve("runs").let { if (it.exists()) it.readLines().size else 0 }

  @AfterEach
  fun forgetTool() {
    tool.setCustomExecutablePath(LocalEelDescriptor, null)
    PyToolProbeCache.getInstance().invalidate(LocalEelDescriptor)
  }

  @Test
  fun `a tool with no executable is missing`(): Unit = timeoutRunBlocking {
    assertEquals(PyToolStatus.Missing, status())
  }

  @Test
  fun `a tool that gives its version works, and runs once`(): Unit = timeoutRunBlocking {
    install("echo py-tool-status-test 1.2.3")

    assertEquals(PyToolStatus.Works(executable, Version("1.2.3")), status())
    assertEquals(PyToolStatus.Works(executable, Version("1.2.3")), status())
    assertEquals(1, runs)
  }

  @Test
  fun `a tool with an output that has no version works`(): Unit = timeoutRunBlocking {
    install("echo hello")

    assertEquals(PyToolStatus.Works(executable, version = null), status())
  }

  @Test
  fun `a tool that ends with an error code is broken until the machine is invalidated`(): Unit = timeoutRunBlocking {
    install("echo No Python at Python311 >&2; exit 103")

    val broken = assertInstanceOf(PyToolStatus.Broken::class.java, status())
    assertTrue("No Python at Python311" in broken.error.message, broken.error.message)
    status()
    assertEquals(1, runs, "a broken tool must not run for each question")

    install("echo py-tool-status-test 2.0")
    PyToolProbeCache.getInstance().invalidate(LocalEelDescriptor)
    assertEquals(PyToolStatus.Works(executable, Version("2.0")), status())
  }

  @Test
  fun `a tool that the machine cannot start is broken`(): Unit = timeoutRunBlocking {
    install("exit 0", interpreter = "/no/such/python")

    assertInstanceOf(PyToolStatus.Broken::class.java, status())
  }

  @Test
  @RegistryKey(key = "python.tool.probe.timeout.seconds", value = "1")
  fun `a tool that gives no answer in time is unknown, and is asked again`(): Unit = timeoutRunBlocking {
    // The process ends soon after the limit: `ExecService` reports a timeout only when the process has ended.
    install("exec sleep 2")
    assertInstanceOf(PyToolStatus.Unknown::class.java, status())

    install("echo py-tool-status-test 3.0")
    assertEquals(PyToolStatus.Works(executable, Version("3.0")), status())
  }

  private suspend fun status(): PyToolStatus = tool.statusOn(LocalEelDescriptor)

  private fun install(body: String, interpreter: String = "/bin/sh") {
    executable.writeText("#!$interpreter\necho run >> '${dir.resolve("runs")}'\n$body\n")
    check(executable.toFile().setExecutable(true)) { "Cannot make $executable executable" }
    tool.setCustomExecutablePath(LocalEelDescriptor, executable)
  }
}
