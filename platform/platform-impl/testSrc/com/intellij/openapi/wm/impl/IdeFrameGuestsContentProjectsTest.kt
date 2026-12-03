// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The projects of a frame that a popup of a project lists, see [IdeFrameGuests.frameProjectsOf].
 */
@TestApplication
internal class IdeFrameGuestsContentProjectsTest {
  private val owner by projectFixture(openAfterCreation = true)
  private val guest by projectFixture(openAfterCreation = true)
  private val closedGuest by projectFixture()

  @TestDisposable
  private lateinit var disposable: Disposable

  @Test
  fun `the projects of a frame start with the project that asks`() {
    assertThat(IdeFrameGuests.frameProjectsOf(owner)).containsExactly(owner)

    joinFrame(guest)

    assertThat(IdeFrameGuests.frameProjectsOf(owner)).containsExactly(owner, guest)
    assertThat(IdeFrameGuests.frameProjectsOf(guest)).containsExactly(guest, owner)
  }

  @Test
  fun `the projects of a frame hold no guest that still opens`() {
    joinFrame(guest)
    // A guest joins its frame before its open ends. A failed open then takes it out of the frame with no close event.
    joinFrame(closedGuest)

    assertThat(IdeFrameGuests.frameProjectsOf(owner)).containsExactly(owner, guest)
    assertThat(IdeFrameGuests.frameProjectsOf(guest)).containsExactly(guest, owner)
  }

  /** The record of the test window manager: [project] is a frame guest of [owner]. */
  private fun joinFrame(project: Project) {
    val windowManager = WindowManagerEx.getInstanceEx()
    windowManager.addFrameGuest(owner, project)
    Disposer.register(disposable) { windowManager.removeFrameGuest(project) }
  }
}
