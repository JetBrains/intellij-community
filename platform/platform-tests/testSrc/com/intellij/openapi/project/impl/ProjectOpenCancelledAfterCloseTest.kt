// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.project.impl

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.components.ComponentManagerEx
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.io.path.createDirectories

/**
 * An open that takes the frame of a project closes that project first. The close cancels a caller that works in the
 * scope of that project, which is what an action performed in the project frame does. The open then ends after the
 * close, with no project.
 */
@TestApplication
internal class ProjectOpenCancelledAfterCloseTest {
  private val firstDir by tempPathFixture()
  private val secondDir by tempPathFixture()

  @Test
  fun `an open that the close of the project to close cancels disposes the project it prepared`(): Unit = timeoutRunBlocking {
    val manager = ProjectManagerEx.getInstanceEx()
    val projectToClose = checkNotNull(manager.openProjectAsync(firstDir.createDirectories(), createTestOpenProjectOptions())) {
      "cannot open $firstDir"
    }
    val prepared = manager.newProjectAsync(secondDir.createDirectories(), OpenProjectTask {})
    try {
      val callerJob = Job(parent = (projectToClose as ComponentManagerEx).getCoroutineScope().coroutineContext.job)
      val open = CoroutineScope(callerJob).async {
        manager.openProjectAsync(secondDir, OpenProjectTask {
          project = prepared
          this.projectToClose = projectToClose
          forceReuseFrame = true
          showWelcomeScreen = false
        })
      }
      open.join()

      assertThat(open.isCancelled).describedAs("the open is cancelled").isTrue()
      assertThat(projectToClose.isDisposed).describedAs("the project to close is disposed").isTrue()
      assertThat(manager.openProjects).describedAs("open projects").doesNotContain(projectToClose, prepared)
      assertThat(prepared.isDisposed).describedAs("the prepared project is disposed").isTrue()
    }
    finally {
      withContext(NonCancellable) {
        for (project in listOf<Project>(prepared, projectToClose)) {
          if (!project.isDisposed) manager.forceCloseProjectAsync(project, save = false)
        }
      }
    }
  }
}
