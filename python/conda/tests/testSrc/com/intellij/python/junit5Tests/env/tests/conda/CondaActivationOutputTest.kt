// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.env.tests.conda

import com.intellij.openapi.util.SystemInfo
import com.intellij.python.community.impl.conda.CondaPyTool
import com.intellij.python.community.junit5Tests.framework.conda.CondaEnv
import com.intellij.python.community.junit5Tests.framework.conda.PyEnvTestCaseWithConda
import com.intellij.python.community.junit5Tests.framework.conda.createCondaEnv
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.python.junit5Tests.framework.winLockedFile.deleteCheckLocking
import com.intellij.python.sdk.backend.PythonInterpreterRegistry
import com.intellij.python.sdk.backend.binaryPathString
import com.intellij.python.sdk.backend.removeTestInterpreterFromOpenProjects
import com.intellij.python.sdk.common.PyEnvRef
import com.intellij.python.sdk.common.PyInterpreterRef
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.getOrThrow
import com.jetbrains.python.sdk.flavors.conda.PyCondaEnv
import com.jetbrains.python.sdk.flavors.conda.PyCondaEnvIdentity
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.pathString
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

/** PY-95133: an activation script of the env prints to stdout. The env must still give its Python. */
@Subsystems.Interpreters
@Components.Conda
@Layers.Functional
@PyEnvTestCaseWithConda
internal class CondaActivationOutputTest {
  private val projectFixture = projectFixture()
  private val pyProjectFixture = projectFixture.pyProjectFixture()

  @Test
  fun `env with an activation script that prints is added`(@CondaEnv baseEnv: PyCondaEnv, @TempDir path: Path): Unit =
    timeoutRunBlocking(10.minutes) {
      val pyProject = pyProjectFixture.get()
      val envDir = path.resolve("env")
      createCondaEnv(baseEnv, envDir)
      // The full path: conda expands the `~` of a shortened path with `HOME`, which is another directory in a Bazel test.
      val env = PyCondaEnv(PyCondaEnvIdentity.UnnamedEnv(envDir.pathString, isBase = false), baseEnv.fullCondaPathOnTarget)
      addPrintingActivationScript(envDir)

      val created = env.createSdkFromThisEnv(pyProject.project, null, path).getOrThrow()
      try {
        assertThat(Path.of(created.binaryPathString)).exists().startsWith(envDir)
      }
      finally {
        removeTestInterpreterFromOpenProjects(created)
      }

      val registry = PythonInterpreterRegistry.getInstance(pyProject.project)
      val ref = PyInterpreterRef.native(CondaPyTool.getInstance().fusId, PyEnvRef(envDir.pathString))
      val built = registry.build(pyProject, ref).getOrThrow()
      try {
        assertThat(Path.of(built.binaryPathString)).exists().startsWith(envDir)
      }
      finally {
        registry.remove(built)
      }
      deleteCheckLocking(path)
    }

  private fun addPrintingActivationScript(envDir: Path) {
    val scripts = envDir.resolve("etc/conda/activate.d").createDirectories()
    if (SystemInfo.isWindows) {
      scripts.resolve("print.bat").writeText("@echo hello from activate.d\r\n")
    }
    else {
      // The last text has no line end, so the path starts in the middle of a line.
      scripts.resolve("print.sh").writeText("echo 'hello from activate.d'\nprintf 'no line end'\n")
    }
  }
}
