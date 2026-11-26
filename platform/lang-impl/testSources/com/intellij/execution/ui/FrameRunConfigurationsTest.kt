// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.ui

import com.intellij.ide.OpenProjectImplOptions
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesProvider
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesService
import com.intellij.openapi.wm.ex.ProjectFrameCapability
import com.intellij.openapi.wm.ex.ProjectFrameProjectOrderProvider
import com.intellij.openapi.wm.ex.ProjectFrameUiPolicy
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.createDirectories

/** The run projects of a frame with guests, see [FrameRunConfigurations.runProjectsOf]. */
@TestApplication
internal class FrameRunConfigurationsTest {
  private val directoryFixture = tempPathFixture()

  @TestDisposable
  private lateinit var disposable: Disposable

  @AfterEach
  fun closeProjects() {
    // a frame guest closes before the owner of its frame
    for (project in ProjectManager.getInstance().openProjects.sortedByDescending(IdeFrameGuests::isFrameGuest)) {
      PlatformTestUtil.forceCloseProjectWithoutSaving(project)
    }
  }

  @Test
  fun `a project with a frame of its own is the only run project`(): Unit = timeoutRunBlocking {
    val alone = openOwner("alone")

    assertThat(FrameRunConfigurations.runProjectsOf(alone)).containsExactly(alone)
  }

  @Test
  fun `the frame owner and its guests are the run projects`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val first = openGuest("first", owner)
    val second = openGuest("second", owner)
    val other = openOwner("other")

    for (project in listOf(owner, first, second)) {
      assertThat(FrameRunConfigurations.runProjectsOf(project)).describedAs("asked for ${project.name}").containsExactly(owner, first, second)
    }
    assertThat(FrameRunConfigurations.runProjectsOf(other)).containsExactly(other)
  }

  @Test
  fun `a frame owner without run configurations of its own is no run project`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val first = openGuest("first", owner)
    val second = openGuest("second", owner)
    val other = openOwner("other")
    suppressRunConfigurationsOf(owner)

    assertThat(FrameRunConfigurations.runProjectsOf(owner)).containsExactly(first, second)
    assertThat(FrameRunConfigurations.runProjectsOf(second)).containsExactly(first, second)
    assertThat(FrameRunConfigurations.runProjectsOf(other)).containsExactly(other)
  }

  @Test
  fun `a frame owner without run configurations and without guests has no run project`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    suppressRunConfigurationsOf(owner)

    assertThat(FrameRunConfigurations.runProjectsOf(owner)).isEmpty()
  }

  @Test
  fun `the run projects follow the project order of the frame`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val first = openGuest("first", owner)
    val second = openGuest("second", owner)
    ExtensionTestUtil.maskExtensions(ProjectFrameProjectOrderProvider.EP_NAME, listOf(object : ProjectFrameProjectOrderProvider {
      override fun getProjectOrder(frameOwner: Project): List<Project>? = if (frameOwner === owner) listOf(second, owner, first) else null
    }), disposable)

    assertThat(FrameRunConfigurations.runProjectsOf(first)).containsExactly(second, owner, first)
  }

  @Test
  fun `a closed guest is no run project`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val first = openGuest("first", owner)
    val second = openGuest("second", owner)

    withContext(Dispatchers.IO) { PlatformTestUtil.forceCloseProjectWithoutSaving(first) }

    assertThat(FrameRunConfigurations.runProjectsOf(owner)).containsExactly(owner, second)
  }

  private fun suppressRunConfigurationsOf(owner: Project) {
    ExtensionTestUtil.maskExtensions(ProjectFrameCapabilitiesService.EP_NAME, listOf(object : ProjectFrameCapabilitiesProvider {
      override fun getCapabilities(project: Project): Set<ProjectFrameCapability> {
        return if (project === owner) setOf(ProjectFrameCapability.SUPPRESS_OWN_RUN_CONFIGURATIONS) else emptySet()
      }

      override fun getUiPolicy(project: Project, capabilities: Set<ProjectFrameCapability>): ProjectFrameUiPolicy? = null
    }), disposable)
  }

  private suspend fun openOwner(name: String): Project {
    return open(directory(name), OpenProjectTask(createTestOpenProjectOptions()) { isNewProject = true })
  }

  private suspend fun openGuest(name: String, owner: Project): Project {
    return open(directory(name), OpenProjectTask(createTestOpenProjectOptions()) {
      isNewProject = true
      implOptions = OpenProjectImplOptions(frameOwner = owner)
    })
  }

  private suspend fun open(path: Path, options: OpenProjectTask): Project {
    return checkNotNull(ProjectManagerEx.getInstanceEx().openProjectAsync(path, options)) { "No project opened at $path" }
  }

  private suspend fun directory(name: String): Path = withContext(Dispatchers.IO) {
    directoryFixture.get().resolve(name).createDirectories()
  }
}
