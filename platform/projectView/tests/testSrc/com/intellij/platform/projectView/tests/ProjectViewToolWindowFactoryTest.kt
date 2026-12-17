// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.projectView.tests

import com.intellij.ide.projectView.impl.isProjectViewSplitAsync
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesProvider
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesService
import com.intellij.openapi.wm.ex.ProjectFrameCapability
import com.intellij.openapi.wm.ex.ProjectFrameUiPolicy
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import com.intellij.ide.projectView.impl.ProjectViewToolWindowFactory as LegacyProjectViewToolWindowFactory
import com.intellij.platform.projectView.frontend.window.ProjectViewToolWindowFactory as SplitProjectViewToolWindowFactory

@TestApplication
internal class ProjectViewToolWindowFactoryTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val project: Project get() = projectFixture.get()

  @TestDisposable
  private lateinit var disposable: Disposable

  @Test
  fun isNotApplicableWhenProjectViewIsSuppressed(): Unit = timeoutRunBlocking {
    setCapabilities(setOf(ProjectFrameCapability.SUPPRESS_PROJECT_VIEW))

    assertThat(createFactory().isApplicableAsync(project)).isFalse()
  }

  @Test
  fun isApplicableWhenProjectViewIsNotSuppressed(): Unit = timeoutRunBlocking {
    setCapabilities(emptySet())

    assertThat(createFactory().isApplicableAsync(project)).isTrue()
  }

  /**
   * Creates the factory of the Project tool window for the Project View that the registry enables.
   */
  private suspend fun createFactory(): ToolWindowFactory {
    return if (isProjectViewSplitAsync()) SplitProjectViewToolWindowFactory() else LegacyProjectViewToolWindowFactory()
  }

  private fun setCapabilities(capabilities: Set<ProjectFrameCapability>) {
    val provider = object : ProjectFrameCapabilitiesProvider {
      override fun getCapabilities(project: Project): Set<ProjectFrameCapability> = capabilities

      override fun getUiPolicy(project: Project, capabilities: Set<ProjectFrameCapability>): ProjectFrameUiPolicy? = null
    }
    ExtensionTestUtil.maskExtensions(ProjectFrameCapabilitiesService.EP_NAME, listOf(provider), disposable)
  }
}
