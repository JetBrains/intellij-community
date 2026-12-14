// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesProvider
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesService
import com.intellij.openapi.wm.ex.ProjectFrameCapability
import com.intellij.openapi.wm.ex.ProjectFrameUiPolicy
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.invariantSeparatorsPathString

/**
 * The rows of the recent projects with no location for the user, see [RecentProjectOwnLocationSuppressor]. The tests read
 * the rows with `getActionsWithoutGroups`, as the Dock menu and the jump list do.
 */
@TestApplication
internal class RecentProjectOwnLocationSuppressorTest {
  private val directoryFixture = tempPathFixture()
  private val owner by projectFixture(openAfterCreation = true)
  private val other by projectFixture(openAfterCreation = true)

  @TestDisposable
  private lateinit var disposable: Disposable

  @Test
  fun `a project with no location shows its name and no path`() {
    val internalPath = addRow("internal/app")
    val plainPath = addRow("plain/app")

    // the control: the platform tells two rows of one name apart by their paths
    assertThat(rowOf(internalPath).nameToDisplayAsText).contains("internal")
    assertThat(rowOf(plainPath).nameToDisplayAsText).contains("plain")

    suppressLocation(mapOf(internalPath to "Shown Name"))

    val row = rowOf(internalPath)
    assertThat(row.nameToDisplayAsText).isEqualTo("Shown Name")
    assertThat(row.projectNameToDisplay).isEqualTo("Shown Name")
    assertThat(row.projectPathToDisplay).isNull()
    assertThat(row.branchName).isNull()
    assertThat(row.projectPath).isEqualTo(internalPath)
    val event = TestActionEvent.createTestEvent(row)
    row.update(event)
    assertThat(event.presentation.text).isEqualTo("Shown Name")
    assertThat(event.presentation.description).isNull()

    val plainRow = rowOf(plainPath)
    assertThat(plainRow.javaClass).isEqualTo(ReopenProjectAction::class.java)
    assertThat(plainRow.nameToDisplayAsText).startsWith("app").doesNotContain("plain")
    assertThat(plainRow.projectPathToDisplay).isNotNull()
  }

  @Test
  fun `two projects with a location and one name keep their paths`() {
    val internalPath = addRow("internal/app")
    val firstPath = addRow("first/app")
    val secondPath = addRow("second/app")
    suppressLocation(mapOf(internalPath to "app"))

    assertThat(rowOf(firstPath).nameToDisplayAsText).contains("first")
    assertThat(rowOf(secondPath).nameToDisplayAsText).contains("second")
  }

  @Test
  fun `one list asks for the names once and gives its recent paths`() {
    val internalPath = addRow("internal/app")
    val plainPath = addRow("plain/app")
    val requests = ArrayList<Collection<String>>()
    ExtensionTestUtil.maskExtensions(
      RecentProjectOwnLocationSuppressor.EP_NAME,
      listOf(object : RecentProjectOwnLocationSuppressor {
        override fun namesOfProjectsWithNoLocation(paths: Collection<String>): Map<String, String> {
          requests.add(paths.toList())
          return emptyMap()
        }
      }),
      disposable,
    )

    RecentProjectListActionProvider().getActionsWithoutGroups()

    assertThat(requests).hasSize(1)
    assertThat(requests.single()).contains(internalPath, plainPath)
  }

  @Test
  fun `an open project with no location gives no path to a row of its name`() {
    val rowPath = addRow("plain/${owner.name}")
    assertThat(rowOf(rowPath).nameToDisplayAsText).contains("plain")

    ExtensionTestUtil.maskExtensions(
      ProjectFrameCapabilitiesService.EP_NAME,
      listOf(object : ProjectFrameCapabilitiesProvider {
        override fun getCapabilities(project: Project): Set<ProjectFrameCapability> {
          return if (project === owner) setOf(ProjectFrameCapability.SUPPRESS_OWN_LOCATION) else emptySet()
        }

        override fun getUiPolicy(project: Project, capabilities: Set<ProjectFrameCapability>): ProjectFrameUiPolicy? = null
      }),
      disposable,
    )

    assertThat(rowOf(rowPath).nameToDisplayAsText).startsWith(owner.name).doesNotContain("plain")
  }

  @Test
  fun `an open frame guest gives no path to a row of its name`() {
    val rowPath = addRow("plain/${other.name}")
    assertThat(rowOf(rowPath).nameToDisplayAsText).contains("plain")

    val windowManager = WindowManagerEx.getInstanceEx()
    windowManager.addFrameGuest(owner, other)
    Disposer.register(disposable) { windowManager.removeFrameGuest(other) }

    assertThat(rowOf(rowPath).nameToDisplayAsText).startsWith(other.name).doesNotContain("plain")
  }

  private fun suppressLocation(names: Map<String, String>) {
    ExtensionTestUtil.maskExtensions(
      RecentProjectOwnLocationSuppressor.EP_NAME,
      listOf(object : RecentProjectOwnLocationSuppressor {
        override fun namesOfProjectsWithNoLocation(paths: Collection<String>): Map<String, String> = names.filterKeys { it in paths }
      }),
      disposable,
    )
  }

  private fun rowOf(path: String): ReopenProjectAction =
    RecentProjectListActionProvider().getActionsWithoutGroups().filterIsInstance<ReopenProjectAction>().single { it.projectPath == path }

  /** Adds a recent projects row for the new directory [relativePath], and returns the path of the row. */
  private fun addRow(relativePath: String): String {
    val directory: Path = directoryFixture.get().resolve(relativePath).createDirectories()
    val rowPath = directory.invariantSeparatorsPathString
    val recentProjects = RecentProjectsManagerBase.getInstanceEx()
    recentProjects.addRecentPath(rowPath, RecentProjectMetaInfo())
    Disposer.register(disposable) { recentProjects.removePath(rowPath) }
    return rowPath
  }
}
