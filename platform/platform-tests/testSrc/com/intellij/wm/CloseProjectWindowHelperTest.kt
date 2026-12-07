// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.wm

import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.wm.impl.CloseProjectWindowHelper
import com.intellij.testFramework.assertions.Assertions.assertThat
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test

@TestApplication
class CloseProjectWindowHelperTest {
  @Test
  fun `on Windows closing last project leads to exit`(): Unit = timeoutRunBlocking {
    val helper = object : TestCloseProjectWindowHelper() {
      override val isMacSystemMenu = false

      override fun getNumberOfOpenedProjects() = 1
    }

    withContext(Dispatchers.EDT) {
      helper.windowClosing(null)
    }

    assertThat(helper.wasQuitAppCalled).isTrue()
    assertThat(helper.wasShowWelcomeFrameIfNoProjectOpenedCalled).isFalse()
  }

  @Test
  fun `on macOS closing last project leads to show welcome screen`(): Unit = timeoutRunBlocking {
    val helper = object : TestCloseProjectWindowHelper() {
      override val isMacSystemMenu = true

      override fun getNumberOfOpenedProjects() = 1
    }

    withContext(Dispatchers.EDT) {
      helper.windowClosing(null)
    }

    assertThat(helper.wasQuitAppCalled).isFalse()
    assertThat(helper.wasShowWelcomeFrameIfNoProjectOpenedCalled).isTrue()
  }

  // well, not clear is listener will be called for the case when no opened projects at all, but just to be sure
  @Test
  fun `on Windows closing if no opened projects leads to exit`(): Unit = timeoutRunBlocking {
    val helper = object : TestCloseProjectWindowHelper() {
      override val isMacSystemMenu = false

      override fun getNumberOfOpenedProjects() = 0
    }

    withContext(Dispatchers.EDT) {
      helper.windowClosing(null)
    }

    assertThat(helper.wasQuitAppCalled).isTrue()
    assertThat(helper.wasShowWelcomeFrameIfNoProjectOpenedCalled).isFalse()
  }

  @Test
  fun `on macOS closing if no opened projects leads to exit`(): Unit = timeoutRunBlocking {
    val helper = object : TestCloseProjectWindowHelper() {
      override val isMacSystemMenu = true

      override fun getNumberOfOpenedProjects() = 0
    }

    withContext(Dispatchers.EDT) {
      helper.windowClosing(null)
    }

    assertThat(helper.wasQuitAppCalled).isTrue()
    assertThat(helper.wasShowWelcomeFrameIfNoProjectOpenedCalled).isFalse()
  }

  @Test
  fun `on macOS closing a tab with tabbed project view`(): Unit = timeoutRunBlocking {
    val helper = object : TestCloseProjectWindowHelper() {
      override val isMacSystemMenu = true

      override fun isMacOsTabbedProjectView(project: Project?): Boolean = true
      override fun isCloseTab(project: Project?): Boolean = true
      override fun couldReturnToWelcomeScreen(projects: Array<Project>): Boolean = false
    }

    withContext(Dispatchers.EDT) {
      helper.windowClosing(null)
    }

    assertThat(helper.wasQuitAppCalled).isFalse()
    assertThat(helper.wasShowWelcomeFrameIfNoProjectOpenedCalled).isTrue()
  }

  @Test
  fun `on macOS closing an application with tabbed project view when should show welcome screen`(): Unit = timeoutRunBlocking {
    val helper = object : TestCloseProjectWindowHelper() {
      override val isMacSystemMenu = true

      override fun isMacOsTabbedProjectView(project: Project?): Boolean = true
      override fun isCloseTab(project: Project?): Boolean = false
      override fun couldReturnToWelcomeScreen(projects: Array<Project>): Boolean = true
    }

    withContext(Dispatchers.EDT) {
      helper.windowClosing(null)
    }

    assertThat(helper.wasQuitAppCalled).isFalse()
    assertThat(helper.wasShowWelcomeFrameIfNoProjectOpenedCalled).isTrue()
  }

  @Test
  fun `on macOS closing an application with tabbed project view when should not show welcome screen`(): Unit = timeoutRunBlocking {
    val helper = object : TestCloseProjectWindowHelper() {
      override val isMacSystemMenu = true

      override fun isMacOsTabbedProjectView(project: Project?): Boolean = true
      override fun isCloseTab(project: Project?): Boolean = false
      override fun couldReturnToWelcomeScreen(projects: Array<Project>): Boolean = false
    }

    withContext(Dispatchers.EDT) {
      helper.windowClosing(null)
    }

    assertThat(helper.wasQuitAppCalled).isTrue()
    assertThat(helper.wasShowWelcomeFrameIfNoProjectOpenedCalled).isFalse()
  }

  @Test
  fun `on Windows closing a frame with project tabs closes the tab group`(): Unit = timeoutRunBlocking {
    val project = ProjectManager.getInstance().defaultProject
    val helper = object : TestCloseProjectWindowHelper() {
      override val isMacSystemMenu = false

      override fun getNumberOfOpenedProjects() = 1
      override fun getTabGroupProjectsToClose(project: Project?): List<Project> = listOfNotNull(project)
    }

    withContext(Dispatchers.EDT) {
      helper.windowClosing(project)
    }

    assertThat(helper.closedTabGroupProjects).containsExactly(project)
    assertThat(helper.wasQuitAppCalled).isFalse()
    assertThat(helper.wasShowWelcomeFrameIfNoProjectOpenedCalled).isFalse()
  }

  @Test
  fun `on Windows closing a tab with project tabs closes only the tab`(): Unit = timeoutRunBlocking {
    val project = ProjectManager.getInstance().defaultProject
    val helper = object : TestCloseProjectWindowHelper() {
      override val isMacSystemMenu = false

      override fun getNumberOfOpenedProjects() = 2
      override fun getTabGroupProjectsToClose(project: Project?): List<Project> = emptyList()
    }

    withContext(Dispatchers.EDT) {
      helper.windowClosing(project)
    }

    assertThat(helper.closedTabGroupProjects).isNull()
    assertThat(helper.wasQuitAppCalled).isFalse()
    assertThat(helper.wasShowWelcomeFrameIfNoProjectOpenedCalled).isTrue()
  }
}

open class TestCloseProjectWindowHelper : CloseProjectWindowHelper() {
  var closedTabGroupProjects: List<Project>? = null
    private set

  var wasQuitAppCalled = false
    private set

  var wasShowWelcomeFrameIfNoProjectOpenedCalled = false
    private set

  override val isShowWelcomeScreenFromSettings = true

  override fun quitApp() {
    assertThat(wasQuitAppCalled).isFalse()
    wasQuitAppCalled = true
  }

  override fun closeProjectAndShowWelcomeFrameIfNoProjectOpened(project: Project?) {
    assertThat(wasShowWelcomeFrameIfNoProjectOpenedCalled).isFalse()
    wasShowWelcomeFrameIfNoProjectOpenedCalled = true
  }

  override fun closeTabGroupAndShowWelcomeFrameIfNoProjectOpened(project: Project, tabGroupProjects: List<Project>) {
    assertThat(closedTabGroupProjects).isNull()
    closedTabGroupProjects = tabGroupProjects
  }
}