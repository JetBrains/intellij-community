// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.ui.Splitter
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import javax.swing.SwingConstants

@TestApplication
internal class SplitterActionTest {
  private val projectFixture = projectFixture(
    openProjectTask = OpenProjectTask {
      beforeInitTasks += { it.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true) }
    },
    openAfterCreation = true,
  )
  private val managerFixture = projectFixture.fileEditorManagerFixture()

  private val manager: FileEditorManagerImpl
    get() = managerFixture.get()

  @Test
  fun `change orientation changes the window of the event`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    manager.openFile(LightVirtualFile("orientation.txt"), true)
    val outer = requireNotNull(manager.currentWindow)
    val middle = requireNotNull(outer.split(orientation = SwingConstants.VERTICAL, forceSplit = true, virtualFile = null, focusNew = false))
    requireNotNull(middle.split(orientation = SwingConstants.VERTICAL, forceSplit = true, virtualFile = null, focusNew = false))
    assertThat(outer.owner.getOrderedWindows()).hasSize(3)
    outer.setAsCurrentWindow(false)
    assertThat(manager.currentWindow).isSameAs(outer)
    val outerSplitter = splitterOf(outer)
    val eventSplitter = splitterOf(middle)
    assertThat(eventSplitter).isNotSameAs(outerSplitter)
    val outerOrientation = outerSplitter.orientation
    val eventOrientation = eventSplitter.orientation

    val action = SplitterAction.ChangeOrientation()
    val context = SimpleDataContext.builder()
      .add(CommonDataKeys.PROJECT, manager.project)
      .add(EditorWindow.DATA_KEY, middle)
      .build()
    action.actionPerformed(TestActionEvent.createTestEvent(action, context))

    assertThat(eventSplitter.orientation).isEqualTo(!eventOrientation)
    assertThat(outerSplitter.orientation).isEqualTo(outerOrientation)
  }

  private fun splitterOf(window: EditorWindow): Splitter = window.component.parent as Splitter
}
