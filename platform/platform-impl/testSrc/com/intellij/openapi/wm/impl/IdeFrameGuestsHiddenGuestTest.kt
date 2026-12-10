// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.options.newEditor.SettingsFrameProjects
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesProvider
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesService
import com.intellij.openapi.wm.ex.ProjectFrameCapability
import com.intellij.openapi.wm.ex.ProjectFrameUiPolicy
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * A frame guest with [ProjectFrameCapability.HIDDEN_FRAME_GUEST]: the frame shows its editors, and the frame UI lists it
 * as no project, see [IdeFrameGuests.isHiddenGuest].
 */
@TestApplication
internal class IdeFrameGuestsHiddenGuestTest {
  private val owner by projectFixture(openAfterCreation = true)
  private val guest by projectFixture(openAfterCreation = true)
  private val hidden by projectFixture(openAfterCreation = true)

  @TestDisposable
  private lateinit var disposable: Disposable

  @BeforeEach
  fun setUp() {
    ExtensionTestUtil.maskExtensions(
      ProjectFrameCapabilitiesService.EP_NAME,
      listOf(object : ProjectFrameCapabilitiesProvider {
        override fun getCapabilities(project: Project): Set<ProjectFrameCapability> {
          return if (project === hidden) setOf(ProjectFrameCapability.HIDDEN_FRAME_GUEST) else emptySet()
        }

        override fun getUiPolicy(project: Project, capabilities: Set<ProjectFrameCapability>): ProjectFrameUiPolicy? = null
      }),
      disposable,
    )
  }

  @Test
  fun `a project with the capability is hidden only as a frame guest`() {
    assertThat(IdeFrameGuests.isHiddenGuest(hidden)).isFalse()

    joinFrame(guest)
    joinFrame(hidden)

    assertThat(IdeFrameGuests.isHiddenGuest(hidden)).isTrue()
    assertThat(IdeFrameGuests.isHiddenGuest(guest)).isFalse()
    assertThat(IdeFrameGuests.isHiddenGuest(owner)).isFalse()
  }

  @Test
  fun `the lists of the frame UI hold no hidden guest`() {
    joinFrame(hidden)
    joinFrame(guest)

    assertThat(IdeFrameGuests.frameGuestsOf(owner)).containsExactly(guest)
    assertThat(IdeFrameGuests.orderedProjectsOf(owner)).containsExactly(owner, guest)
    assertThat(SettingsFrameProjects.listProjects(owner)).containsExactly(owner, guest)
  }

  @Test
  fun `the frame keeps a hidden guest for its close and for its editors`() {
    joinFrame(hidden)
    joinFrame(guest)

    assertThat(IdeFrameGuests.frameGuestsOf(owner, includeHidden = true)).containsExactly(hidden, guest)
    assertThat(IdeFrameGuests.frameProjectsOf(owner)).containsExactly(owner, hidden, guest)
    assertThat(IdeFrameGuests.frameOwnerOf(hidden)).isSameAs(owner)
  }

  @Test
  fun `the title of a frame never names a hidden guest`() {
    joinFrame(hidden)
    joinFrame(guest)
    val windowManager = WindowManagerEx.getInstanceEx()

    windowManager.setActiveProject(guest)
    assertThat(IdeFrameGuests.titleProjectOf(owner, showsFile = true)).isSameAs(guest)

    windowManager.setActiveProject(hidden)
    assertThat(IdeFrameGuests.activeProjectOf(owner)).isSameAs(hidden)
    assertThat(IdeFrameGuests.titleProjectOf(owner, showsFile = true)).isSameAs(owner)
    assertThat(IdeFrameGuests.titleProjectOf(owner, showsFile = false)).isSameAs(owner)
  }

  /** The record of the test window manager: [project] is a frame guest of [owner]. */
  private fun joinFrame(project: Project) {
    val windowManager = WindowManagerEx.getInstanceEx()
    windowManager.addFrameGuest(owner, project)
    Disposer.register(disposable) { windowManager.removeFrameGuest(project) }
  }
}
