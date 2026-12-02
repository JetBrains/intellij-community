// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions

import com.intellij.ide.OpenProjectImplOptions
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import javax.swing.JPanel
import kotlin.io.path.createDirectories
import kotlin.time.Duration.Companion.minutes

/**
 * The popup of Recent Locations lists the places of each project of a frame, and a frame guest can close while the popup
 * is open, see [RecentLocationsAction.closeWithProjects].
 */
@TestApplication
internal class RecentLocationsPopupCloseTest {
  private val directoryFixture = tempPathFixture()

  private val opened = ArrayList<Project>()

  @AfterEach
  fun closeProjects(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      // A guest opens after its frame owner, so the reverse order closes a guest before its owner.
      for (project in opened.asReversed()) {
        if (!project.isDisposed) PlatformTestUtil.forceCloseProjectWithoutSaving(project)
      }
    }
  }

  @Test
  fun `the popup closes when a frame guest of its list closes`(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
    val owner = open("owner", frameOwner = null)
    val guest = open("guest", frameOwner = owner)
    val popup = popupOf(IdeFrameGuests.frameProjectsOf(owner))
    assertThat(popup.isDisposed).isFalse()

    withContext(Dispatchers.EDT) { PlatformTestUtil.forceCloseProjectWithoutSaving(guest) }

    assertThat(popup.isDisposed).isTrue()
  }

  @Test
  fun `the popup stays open when a project that is not in its list closes`(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
    val owner = open("owner", frameOwner = null)
    val other = open("other", frameOwner = null)
    val popup = popupOf(IdeFrameGuests.frameProjectsOf(owner))
    try {
      withContext(Dispatchers.EDT) { PlatformTestUtil.forceCloseProjectWithoutSaving(other) }

      assertThat(popup.isDisposed).isFalse()
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(popup) }
    }
  }

  /** A popup that closes with [projects], as the popup of Recent Locations does. */
  private suspend fun popupOf(projects: List<Project>): JBPopup {
    return withContext(Dispatchers.EDT) {
      JBPopupFactory.getInstance().createComponentPopupBuilder(JPanel(), null).createPopup().also {
        RecentLocationsAction.closeWithProjects(it, projects)
      }
    }
  }

  private suspend fun open(name: String, frameOwner: Project?): Project {
    val path = withContext(Dispatchers.IO) { directoryFixture.get().resolve(name).createDirectories() }
    val options = OpenProjectTask(createTestOpenProjectOptions()) {
      isNewProject = true
      if (frameOwner != null) implOptions = OpenProjectImplOptions(frameOwner = frameOwner)
    }
    val project = checkNotNull(ProjectManagerEx.getInstanceEx().openProjectAsync(path, options)) { "No project opened at $path" }
    opened.add(project)
    return project
  }
}
