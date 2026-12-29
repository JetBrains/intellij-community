// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk

import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.roots.impl.FilePropertyPusher
import com.intellij.openapi.roots.impl.PushedFilePropertiesUpdater
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModel
import com.intellij.python.pyproject.model.evolution.setPythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterRegistry
import com.intellij.python.sdk.backend.addMockPythonInterpreter
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKeyAppLevel
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.impl.PythonLanguageLevelPusher
import com.jetbrains.python.psi.impl.awaitPythonLanguageLevelsForTests
import com.jetbrains.python.tools.sdkTools.PythonMockSdk
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.io.path.createFile
import kotlin.time.Duration.Companion.milliseconds

/** The project files follow the language level of the interpreter, also after a switch to an earlier interpreter. */
@RegistryKeyAppLevel(key = "python.interpreter.library.entries", value = "true")
@TestApplication
@Subsystems.Interpreters
@Layers.Functional
internal class PythonLanguageLevelSwitchTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val pyProjectFixture = projectFixture.pyProjectFixture()
  private val homesFixture = tempPathFixture()

  /**
   * A switch changes the roots two times and the levels one time, so three pushes race. The wrong order does not come at
   * each switch, so the test makes several switches.
   */
  @Test
  fun `the files get the level of the new interpreter after each switch`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    val pyProject = pyProjectFixture.get()
    val baseDir = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(pyProject.baseDir))
    val file = edtWriteAction { baseDir.createChildDirectory(this, "pkg").createChildData(this, "a.py") }
    val interpreters = listOf(LanguageLevel.PYTHON312, LanguageLevel.PYTHON314).map { it to addInterpreter(it) }
    try {
      repeat(10) { switch ->
        val (level, interpreter) = interpreters[switch % interpreters.size]

        // No wait for the snapshot, as in a switch from the widget, see `setOnWorkspace`.
        pyProject.setPythonInterpreter(interpreter, waitForSnapshot = false).orThrow()

        EvoPyProjectModel.getInstance(project).snapshotFlow().first { it.forPyProject(pyProject)?.interpreter == interpreter }
        awaitPythonLanguageLevelsForTests(project)
        // The push of a new level runs in a dumb mode. A task of a background thread can enter the queue after the first wait.
        repeat(2) {
          IndexingTestUtil.suspendUntilIndexesAreReady(project)
          delay(50.milliseconds)
        }
        assertThat(readAction { PythonLanguageLevelPusher.getEffectiveLanguageLevel(project, file) })
          .describedAs("the level after switch $switch")
          .isEqualTo(level)
      }
    }
    finally {
      interpreters.forEach { (_, interpreter) -> PythonInterpreterRegistry.getInstance(project).remove(interpreter) }
    }
  }

  /** A scan reads the level of a module once, so a scan that runs during a switch gives the pusher the old level. */
  @Test
  fun `a scan that holds the old level writes the current one`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    val pyProject = pyProjectFixture.get()
    val baseDir = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(pyProject.baseDir))
    val dir = edtWriteAction { baseDir.createChildDirectory(this, "pkg") }
    val interpreter = addInterpreter(LanguageLevel.PYTHON312)
    try {
      pyProject.setPythonInterpreter(interpreter).orThrow()
      awaitPythonLanguageLevelsForTests(project)
      IndexingTestUtil.suspendUntilIndexesAreReady(project)
      val pusher = checkNotNull(FilePropertyPusher.EP_NAME.findExtension(PythonLanguageLevelPusher::class.java))

      readAction { PushedFilePropertiesUpdater.getInstance(project).findAndUpdateValue(dir, pusher, LanguageLevel.PYTHON314) }

      assertThat(readAction { PythonLanguageLevelPusher.getEffectiveLanguageLevel(project, dir) }).isEqualTo(LanguageLevel.PYTHON312)
    }
    finally {
      PythonInterpreterRegistry.getInstance(project).remove(interpreter)
    }
  }

  /** Adds a mock interpreter with a home of its own. The mock SDKs share one home, so they would be one interpreter. */
  private suspend fun addInterpreter(level: LanguageLevel): PythonInterpreter {
    val sdk = PythonMockSdk.create(level)
    val python = Files.createDirectories(homesFixture.get().resolve("$level/bin")).resolve("python").createFile()
    edtWriteAction { sdk.sdkModificator.apply { homePath = python.toString() }.commitChanges() }
    return PythonInterpreterRegistry.getInstance(projectFixture.get()).addMockPythonInterpreter(pyProjectFixture.get(), sdk)
  }
}
