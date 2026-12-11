// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.nonModalWelcomeScreen.leftPanel

import com.intellij.ide.DataManager
import com.intellij.ide.impl.HeadlessDataManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.LangDataKeys
import com.intellij.openapi.application.UI
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import javax.swing.JComponent

/**
 * Checks the data that the toolbar of the welcome screen left panel gives to its actions.
 */
@TestApplication
internal class WelcomeScreenLeftPanelActionsTest {
  private val pathFixture = tempPathFixture()

  @TestDisposable
  lateinit var disposable: Disposable

  @BeforeEach
  fun setUp() {
    HeadlessDataManager.fallbackToProductionDataManager(disposable)
  }

  @Test
  fun `the toolbar gives the project and the IDE view while the project is open`(): Unit = timeoutRunBlocking {
    val project = newProject()
    try {
      val (dataProject, ideView) = projectAndIdeView(createButtonsComponent(project, this))
      assertSame(project, dataProject)
      assertNotNull(ideView)
    }
    finally {
      ProjectManagerEx.getInstanceEx().forceCloseProjectAsync(project, save = false)
    }
  }

  @Test
  fun `the toolbar gives no project and no IDE view after the project is disposed`(): Unit = timeoutRunBlocking {
    val project = newProject()
    val component = try {
      createButtonsComponent(project, this)
    }
    finally {
      ProjectManagerEx.getInstanceEx().forceCloseProjectAsync(project, save = false)
    }
    val (dataProject, ideView) = projectAndIdeView(component)
    assertNull(dataProject)
    assertNull(ideView)
  }

  private suspend fun newProject(): Project {
    // With ActionManager, the toolbar fills its action group at once and starts no coroutine.
    serviceAsync<ActionManager>()
    return ProjectManagerEx.getInstanceEx().newProjectAsync(pathFixture.get(), createTestOpenProjectOptions())
  }

  private suspend fun createButtonsComponent(project: Project, scope: CoroutineScope): JComponent {
    return withContext(Dispatchers.UI) {
      WelcomeScreenLeftPanelActions(project).createButtonsComponent(scope)
    }
  }

  private suspend fun projectAndIdeView(component: JComponent) = withContext(Dispatchers.UI) {
    val context = DataManager.getInstance().getDataContext(component)
    context.getData(CommonDataKeys.PROJECT) to context.getData(LangDataKeys.IDE_VIEW)
  }
}
