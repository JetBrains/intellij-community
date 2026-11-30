// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk.add.v2

import com.intellij.idea.TestFor
import com.intellij.platform.eel.provider.localEel
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.newProjectWizard.projectPath.ProjectPathFlows
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.FileSystemException
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds

/**
 * The interpreter lists of the Add Interpreter dialog leave the loading state when a step of the list loading fails.
 * Before the fix, each list stayed `null`, so the combo boxes showed "Loading environments..." and the browse button did nothing.
 */
@TestApplication
@Subsystems.Interpreters
@Layers.Functional
internal class PythonAddInterpreterModelLoadingTest {

  @TestFor(issues = ["PY-88576"])
  @Test
  fun `failed venv detection gives empty lists and still reports the failure`(@TempDir projectDir: Path): Unit = timeoutRunBlocking {
    val detectionFailure = FileSystemException(projectDir.toString(), null, "venv detection fails in the test")
    val failingFileSystem = object : FileSystem<PathHolder.Eel> by EelFileSystem(localEel) {
      override suspend fun detectSelectableVenv(projectPathPrefix: Path): List<DetectedSelectableInterpreter<PathHolder.Eel>> =
        throw detectionFailure
    }
    val reportedFailures = CopyOnWriteArrayList<Throwable>()
    val scope = CoroutineScope(
      SupervisorJob() + CoroutineName("Add Interpreter model") + CoroutineExceptionHandler { _, e -> reportedFailures += e }
    )
    try {
      val model = object : PythonAddInterpreterModel<PathHolder.Eel>(ProjectPathFlows.create(projectDir), failingFileSystem) {}
      model.initialize(scope)

      val allInterpreters = withTimeoutOrNull(10.seconds) { model.allInterpreters.filterNotNull().first() }
      val baseInterpreters = withTimeoutOrNull(10.seconds) { model.baseInterpreters.filterNotNull().first() }

      assertThat(allInterpreters).describedAs("The list of all interpreters is still loading").isNotNull().isEmpty()
      assertThat(baseInterpreters).describedAs("The list of base interpreters is still loading").isNotNull()
        .noneMatch { it is DetectedSelectableInterpreter }
      assertThat(reportedFailures).contains(detectionFailure)
    }
    finally {
      scope.cancel()
    }
  }
}
