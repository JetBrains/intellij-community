// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.impl

import com.intellij.ide.RecentProjectsManager
import com.intellij.ide.RecentProjectsManagerBase
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createDirectories

/** A request to open a project that is open already opens nothing, and tells each [AlreadyOpenProjectListener]. */
@TestApplication
@Timeout(120)
internal class AlreadyOpenProjectListenerTest {
  private val directoryFixture = tempPathFixture()

  @Test
  fun `an open of an open project tells the listeners`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val directory = withContext(Dispatchers.IO) {
      directoryFixture.get().resolve("project").also { it.resolve(Project.DIRECTORY_STORE_FOLDER).createDirectories() }
    }
    val project = checkNotNull(ProjectManagerEx.getInstanceEx().openProjectAsync(directory, createTestOpenProjectOptions()))
    try {
      val requested = CopyOnWriteArrayList<Project>()
      application.messageBus.connect(disposable).subscribe(AlreadyOpenProjectListener.TOPIC, AlreadyOpenProjectListener { requested.add(it) })

      assertThat(ProjectUtil.openOrImportAsync(directory)).isSameAs(project)
      assertThat(requested).containsExactly(project)

      val recentProjects = RecentProjectsManager.getInstance() as RecentProjectsManagerBase
      assertThat(recentProjects.openProject(directory, OpenProjectTask())).isSameAs(project)
      assertThat(requested).containsExactly(project, project)
    }
    finally {
      PlatformTestUtil.forceCloseProjectWithoutSaving(project)
    }
  }
}
