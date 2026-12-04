package com.intellij.python.junit5Tests.env.tests.conda

import com.intellij.python.community.junit5Tests.framework.conda.CondaEnv
import com.intellij.python.community.junit5Tests.framework.conda.PyEnvTestCaseWithConda
import com.intellij.python.community.junit5Tests.framework.conda.createCondaEnv
import com.intellij.python.junit5Tests.framework.winLockedFile.deleteCheckLocking
import com.intellij.python.sdk.backend.binaryPathString
import com.intellij.python.sdk.backend.removeTestInterpreterFromOpenProjects
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.getOrThrow
import com.jetbrains.python.sdk.flavors.PythonSdkFlavor
import com.jetbrains.python.sdk.flavors.conda.PyCondaEnv
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes

@Subsystems.Interpreters
@Components.Conda
@Layers.Functional
@PyEnvTestCaseWithConda
internal class CondaSdkCreatorTest {
  private val projectFixture = projectFixture()

  @Test
  fun createSdk(@CondaEnv condaEnv: PyCondaEnv, @TempDir path: Path): Unit = timeoutRunBlocking(10.minutes) {
    val condaPath = path.resolve("foo_bar_buz")
    val env = createCondaEnv(condaEnv, condaPath)
    val interpreter = env.createSdkFromThisEnv(projectFixture.get(), null, path).getOrThrow()
    try {
      PythonSdkFlavor.tryDetectFlavorByLocalPath(Path.of(interpreter.binaryPathString))
      deleteCheckLocking(path)
    }finally {
      removeTestInterpreterFromOpenProjects(interpreter)
    }
  }
}