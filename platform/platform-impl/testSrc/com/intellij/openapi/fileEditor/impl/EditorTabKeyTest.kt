// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.CustomizedDataContext
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.impl.EditorTabKeyImpl
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFilePreCloseCheck
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
internal class EditorTabKeyTest {
  @TestDisposable
  private lateinit var disposable: Disposable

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
  fun `the key gives the facts of its tab`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val (window, composite) = openTab("facts.txt")
    composite.isPinned = true

    val key = EditorTabKeyImpl(window, composite)

    assertThat(key.file).isSameAs(composite.file)
    assertThat(key.isPinned).isEqualTo(composite.isPinned).isTrue()
    assertThat(key.isPreview).isEqualTo(composite.isPreview)
    assertThat(key).isNotEqualTo(EditorTabKeyImpl(window, composite))
  }

  @Test
  fun `close runs the pre-close check`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val (window, composite) = openTab("closed.txt")
    var refuse = true
    val checkedFiles = mutableListOf<VirtualFile>()
    VirtualFilePreCloseCheck.EP_NAME.point.registerExtension(object : VirtualFilePreCloseCheck {
      override fun canCloseFile(file: VirtualFile): Boolean {
        checkedFiles.add(file)
        return !refuse
      }
    }, disposable)
    val key = EditorTabKeyImpl(window, composite)

    key.close()
    assertThat(checkedFiles).containsExactly(composite.file)
    assertThat(window.findTabByComposite(composite)).describedAs("the tab after a refused close").isNotNull()

    refuse = false
    key.close()
    assertThat(window.findTabByComposite(composite)).describedAs("the tab after an allowed close").isNull()
  }

  @Test
  fun `select and setPinned change the tab`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val (window, first) = openTab("first.txt")
    openTab("second.txt")
    assertThat(window.selectedComposite).isNotSameAs(first)
    val pinEvents = mutableListOf<VirtualFile>()
    projectFixture.get().messageBus.connect(disposable).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun filePinStateChanged(source: FileEditorManager, file: VirtualFile) {
        pinEvents.add(file)
      }
    })
    val key = EditorTabKeyImpl(window, first)

    key.select(requestFocus = false)
    assertThat(window.selectedComposite).isSameAs(first)

    key.setPinned(true)
    assertThat(first.isPinned).isTrue()
    assertThat(key.isPinned).isTrue()
    assertThat(pinEvents).containsExactly(first.file)
  }

  @Test
  fun `the snapshot gives the file and the project`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val (window, composite) = openTab("snapshot.txt")
    val key = EditorTabKeyImpl(window, composite)

    val context = CustomizedDataContext.withSnapshot(DataContext.EMPTY_CONTEXT) { sink -> sink.uiDataSnapshot(key) }

    assertThat(context.getData(CommonDataKeys.VIRTUAL_FILE)).isEqualTo(composite.file)
    assertThat(context.getData(CommonDataKeys.VIRTUAL_FILE_ARRAY)).containsExactly(composite.file)
    assertThat(context.getData(CommonDataKeys.PROJECT)).isSameAs(projectFixture.get())
  }

  private fun openTab(name: String): Pair<EditorWindow, EditorComposite> {
    val file = LightVirtualFile(name)
    manager.openBlocking(EditorOpenRequest(file, EditorTabActivation.FOCUS))
    val window = requireNotNull(manager.currentWindow)
    val composite = requireNotNull(window.getComposite(file)) { "no composite of $name" }
    return window to composite
  }
}
