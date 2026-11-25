// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.docking.impl

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.docking.DockManager
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Tests the container query of the dock manager for a project that has no file editor manager yet. */
@TestApplication
internal class DockManagerBeforeEditorStartupTest {
  private val projectFixture = projectFixture(
    openProjectTask = OpenProjectTask {
      beforeInitTasks += { it.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true) }
    },
    openAfterCreation = true,
  )

  @Test
  fun `the container query creates no file editor manager`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val project = projectFixture.get()
    assertThat(FileEditorManagerEx.getInstanceExIfCreated(project)).isNull()
    val dockManager = DockManager.getInstance(project) as DockManagerImpl

    assertThat(dockManager.containersOf(project)).isEmpty()
    assertThat(FileEditorManagerEx.getInstanceExIfCreated(project)).isNull()

    val manager = FileEditorManagerEx.getInstanceEx(project)
    val file = LightVirtualFile("started.txt", "text")
    manager.openFile(file, true)
    try {
      assertThat(dockManager.containersOf(project)).containsExactlyElementsOf(listOfNotNull(manager.dockContainer))
    }
    finally {
      manager.closeFile(file)
    }
  }
}
