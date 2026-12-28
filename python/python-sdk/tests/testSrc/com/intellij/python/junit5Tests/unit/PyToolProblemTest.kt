// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit

import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.python.pytools.backend.PyTool
import com.intellij.python.pytools.backend.PyToolProbeCache
import com.intellij.python.pytools.backend.setCustomExecutablePath
import com.intellij.python.sdk.backend.PyToolProblem
import com.intellij.python.sdk.backend.problemOn
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.packaging.PyPackageName
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText

/** What the IDE says about a tool that it cannot use, and whether an installation of the tool helps. */
@TestApplication
internal class PyToolProblemTest {
  @TempDir
  private lateinit var toolDir: Path

  private val tool = object : PyTool {
    override val packageName: PyPackageName = PyPackageName.from("problem-test-tool")
  }

  @AfterEach
  fun forgetTool() {
    tool.setCustomExecutablePath(LocalEelDescriptor, null)
    PyToolProbeCache.getInstance().invalidate(LocalEelDescriptor)
  }

  @Test
  fun `a tool that the machine does not have can be installed`(): Unit = timeoutRunBlocking {
    val problem = tool.problemOn(LocalEelDescriptor)

    assertThat(problem).isInstanceOf(PyToolProblem.Missing::class.java)
    assertThat((problem as PyToolProblem.Missing).canInstall).isTrue()
    assertThat(problem.message).isEqualTo("problem-test-tool is not installed")
  }

  @Test
  fun `an installation does not help when the path in the settings is gone`(): Unit = timeoutRunBlocking {
    val gone = toolDir.resolve("gone")
    tool.setCustomExecutablePath(LocalEelDescriptor, gone)

    val problem = tool.problemOn(LocalEelDescriptor)

    assertThat(problem).isInstanceOf(PyToolProblem.Missing::class.java)
    assertThat((problem as PyToolProblem.Missing).canInstall).isFalse()
    assertThat(problem.message).isEqualTo("The path of problem-test-tool in the settings does not exist: $gone")
  }

  @Test
  @DisabledOnOs(OS.WINDOWS, disabledReason = "The tool is a shell script")
  fun `the executable that an environment names is enough`(): Unit = timeoutRunBlocking {
    val own = toolDir.resolve("own")
    own.writeText("#!/bin/sh\necho problem-test-tool 1.0\n")
    check(own.toFile().setExecutable(true)) { "Cannot make $own executable" }

    assertThat(tool.problemOn(LocalEelDescriptor, knownPath = own)).isNull()
  }
}
