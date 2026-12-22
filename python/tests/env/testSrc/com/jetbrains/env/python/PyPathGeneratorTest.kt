// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.python

import com.intellij.execution.target.TargetProgressIndicator
import com.intellij.execution.target.local.LocalTargetEnvironmentRequest
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.python.junit5Tests.framework.env.RequiresPyEnvConfiguration
import com.intellij.python.junit5Tests.framework.env.RunOnEnvironments
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.buildInterpreterForTestsBlocking
import com.intellij.python.test.env.common.PredefinedPyEnvironments
import com.jetbrains.python.fixtures.setPythonInterpreterForTests
import com.jetbrains.env.PyExecutionFixtureTestTask
import com.jetbrains.env.pyTaskRunnerFixture
import com.jetbrains.python.getOrThrow
import com.jetbrains.python.run.PythonCommandLineState
import com.jetbrains.python.run.collectPythonPath
import com.jetbrains.python.tools.sdkTools.SdkCreationType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

@RequiresPyEnvConfiguration
@RunOnEnvironments(
  PredefinedPyEnvironments.VANILLA_2_7,
  PredefinedPyEnvironments.VENV_3_8_FULL,
  PredefinedPyEnvironments.VENV_3_9,
  PredefinedPyEnvironments.VENV_3_10,
  PredefinedPyEnvironments.VENV_3_11,
  PredefinedPyEnvironments.VENV_3_12_DJANGO,
  PredefinedPyEnvironments.VENV_3_13,
  PredefinedPyEnvironments.VENV_3_14,
)
internal class PyPathGeneratorTest {
  private val runner by pyTaskRunnerFixture()

  @Test
  fun `test only source dirs are added to PYTHONPATH`() {
    runner.run(object : PyExecutionFixtureTestTask(null) {
      override fun runTestOn(sdkHome: String, interpreter: PythonInterpreter?) {
        val module = myFixture.module
        val pythonInterpreter = interpreter ?: createTempSdk(sdkHome, SdkCreationType.EMPTY_SDK).buildInterpreterForTestsBlocking(myFixture.project).getOrThrow()
        setPythonInterpreterForTests(module, pythonInterpreter)

        var myFile: VirtualFile? = null
        var myDir: VirtualFile? = null

        runWriteActionAndWait {
          ModuleRootManager.getInstance(module).modifiableModel.apply {
            contentEntries[0].apply {
              myFile = file!!.createChildData(this@PyPathGeneratorTest, "my_file.txt")
              myDir = file!!.createChildDirectory(this@PyPathGeneratorTest, "my_dir")
              assertNotNull(myFile)
              assertNotNull(myDir)
              addSourceFolder(myFile, false) // add file as a source root
              addSourceFolder(myDir, false) // add directory as a source root
            }
            commit()
          }
        }

        fun assertContains(expected: Boolean = true, paths: Collection<String>, file: VirtualFile) {
          val independentPaths = paths.map { FileUtil.toSystemIndependentName(it) }
          assertNotNull(file.canonicalPath)
          val expectedPath = FileUtil.toSystemIndependentName(file.canonicalPath!!)
          if (expected) {
            assertThat(independentPaths).contains(expectedPath)
          }
          else {
            assertThat(independentPaths).doesNotContain(expectedPath)
          }
        }

        // Old (pre-target) API
        var paths = PythonCommandLineState.collectPythonPath(module, true, true)
        assertContains(expected = false, paths = paths, file = myFile!!)
        assertContains(paths = paths, file = myDir!!)

        // New (target) API
        val env = LocalTargetEnvironmentRequest().prepareEnvironment(TargetProgressIndicator.EMPTY)
        paths = collectPythonPath(myFixture.project, module, pythonInterpreter, null, true, true)
          .map { it.apply(env) }
        assertContains(expected = false, paths = paths, file = myFile)
        assertContains(paths = paths, file = myDir)
      }
    })
  }
}