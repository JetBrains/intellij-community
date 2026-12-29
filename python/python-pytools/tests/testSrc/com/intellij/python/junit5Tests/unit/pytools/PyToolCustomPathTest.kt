// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.pytools

import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.project.projectId
import com.intellij.python.pytools.backend.PyTool
import com.intellij.python.pytools.backend.getCustomExecutablePath
import com.intellij.python.pytools.backend.setCustomExecutablePath
import com.intellij.python.pytools.common.PyToolApi
import com.intellij.python.pytools.common.PyToolPathRequest
import com.intellij.python.pytools.common.PyToolRequest
import com.intellij.python.pytools.common.PyToolSetPathRequest
import com.intellij.python.pytools.common.PyToolValidationDto
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.jetbrains.python.packaging.PyPackageName
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText

/** The settings pages of the tools check and save a custom path of an executable with [PyToolApi]. */
@TestFor(issues = ["PY-95321"])
@TestApplication
internal class PyToolCustomPathTest {
  private val projectFixture = projectFixture()

  @TempDir
  private lateinit var dir: Path

  private val tool = object : PyTool {
    override val packageName: PyPackageName = PyPackageName.from("py-tool-custom-path-test")
  }

  private val request get() = PyToolRequest(projectFixture.get().projectId(), tool.fusId)

  @BeforeEach
  fun registerTool(@TestDisposable disposable: Disposable) {
    ExtensionTestUtil.addExtensions(PyTool.EP_NAME, listOf(tool), disposable)
    Disposer.register(disposable) { tool.setCustomExecutablePath(LocalEelDescriptor, null) }
  }

  @Test
  @DisabledOnOs(OS.WINDOWS, disabledReason = "The tool is a shell script")
  fun `a chosen executable is valid and is saved`(): Unit = timeoutRunBlocking {
    val executable = dir.resolve("tool")
    executable.writeText("#!/bin/sh\necho py-tool-custom-path-test 1.2.3\n")
    check(executable.toFile().setExecutable(true))

    val result = PyToolApi.getInstance().validatePath(PyToolPathRequest(request, executable.toString()))
    assertEquals(PyToolValidationDto.Valid("1.2.3", executable.toString()), result)

    PyToolApi.getInstance().setPath(PyToolSetPathRequest(request, result.path))
    assertEquals(executable, tool.getCustomExecutablePath(LocalEelDescriptor))
  }

  @Test
  fun `a text that is no absolute path is invalid`(): Unit = timeoutRunBlocking {
    for (raw in listOf("tool", "/no\u0000path")) {
      val result = PyToolApi.getInstance().validatePath(PyToolPathRequest(request, raw))

      assertEquals(raw, assertInstanceOf(PyToolValidationDto.Invalid::class.java, result).path)
    }
  }
}
