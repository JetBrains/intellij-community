// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit

import com.intellij.idea.TestFor
import com.intellij.openapi.application.readAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.python.pyproject.model.evolution.setPythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterRegistry
import com.intellij.python.sdk.backend.addMockPythonInterpreter
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntilAssertSucceeds
import com.intellij.testFramework.junit5.SystemPropertyClassLevel
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.PlatformUtils
import com.jetbrains.python.module.PyModuleService
import com.jetbrains.python.project.PyProject.Companion.asPyProject
import com.jetbrains.python.project.asPyProjectCandidate
import com.jetbrains.python.sdk.inspections.PyInterpreterNotificationProvider
import com.jetbrains.python.tools.sdkTools.PythonMockSdk
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.seconds

/** The "no interpreter" notification in a module that is no Python project, as in an empty project of IntelliJ IDEA. */
@TestApplication
// The application of these tests is PyCharm, where every module is a Python project. It starts before this takes effect.
@SystemPropertyClassLevel(PlatformUtils.PLATFORM_PREFIX_KEY, PlatformUtils.IDEA_PREFIX)
@TestFor(issues = ["PY-95201"])
internal class PyInterpreterNotificationInPlainModuleTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val moduleDir = tempPathFixture(prefix = "plain")
  private val moduleFixture = projectFixture.moduleFixture(moduleDir, addPathToSourceRoot = true)

  private val project get() = projectFixture.get()
  private val module get() = moduleFixture.get()

  @BeforeEach
  fun checkModuleIsPlain() {
    assertFalse(PyModuleService.getInstance(project).isPythonModule(module), "the module must not be a Python one")
  }

  @Test
  fun `a Python file shows the notification and the module stays as it is`(): Unit = timeoutRunBlocking {
    val file = createFile("main.py", "import requests\n")
    val provider = PyInterpreterNotificationProvider()

    waitUntilAssertSucceeds(timeout = 10.seconds) {
      readAction { assertNotNull(provider.collectNotificationData(project, file), "Expected a notification for main.py") }
    }

    assertNull(module.asPyProject(), "The notification must not make the module a Python project")
  }

  @Test
  fun `a README file shows no notification`(): Unit = timeoutRunBlocking {
    createFile("main.py", "")
    val file = createFile("README.md", "# Test\n")

    readAction { assertNull(PyInterpreterNotificationProvider().collectNotificationData(project, file)) }
  }

  @Test
  fun `the notification goes away when the module gets an interpreter`(): Unit = timeoutRunBlocking {
    val file = createFile("main.py", "import requests\n")
    val provider = PyInterpreterNotificationProvider()
    waitUntilAssertSucceeds(timeout = 10.seconds) {
      readAction { assertNotNull(provider.collectNotificationData(project, file)) }
    }

    // As the link of the notification does it.
    val pyProject = checkNotNull(module.asPyProjectCandidate()) { "No content root" }
    val interpreter = PythonInterpreterRegistry.getInstance(project).addMockPythonInterpreter(pyProject, PythonMockSdk.create())
    pyProject.setPythonInterpreter(interpreter).orThrow()

    waitUntilAssertSucceeds(timeout = 10.seconds) {
      readAction { assertNull(provider.collectNotificationData(project, file), "Expected no notification with an interpreter") }
    }
    // Null also while the fixes load, so check that the module is now one that the widget shows.
    assertNotNull(module.asPyProject(), "The module must be a Python project now")
  }

  private fun createFile(name: String, content: String): VirtualFile {
    val path = moduleDir.get().resolve(name)
    path.writeText(content)
    return checkNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(path)) { "No $path" }
  }
}
