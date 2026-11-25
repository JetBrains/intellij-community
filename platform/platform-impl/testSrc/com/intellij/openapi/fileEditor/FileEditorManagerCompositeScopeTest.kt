// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorCompositeProvider
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.FileEditorOpenOptionsHint
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.fileEditor.FileEntry
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.docking.DockManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertFailsWith

@TestApplication
@Suppress("DEPRECATION")
class FileEditorManagerCompositeScopeTest : FileEditorManagerTestBase() {
  @Test
  fun testFailedRestoreDisposesCompositeAfterScopeCancellation(): Unit = timeoutRunBlocking {
    val first = LightVirtualFile("first.txt", PlainTextFileType.INSTANCE, "first")
    val second = LightVirtualFile("second.txt", PlainTextFileType.INSTANCE, "second")
    val state = createRestoreState(first, second)
    var created: EditorComposite? = null
    val disposals = AtomicInteger()
    ExtensionPointName.create<EditorCompositeProvider>("com.intellij.editorCompositeProvider").point.registerExtension(
      object : EditorCompositeProvider {
        override fun createComposite(
          project: Project,
          file: VirtualFile,
          window: EditorWindow,
          fileEntry: FileEntry?,
          hint: FileEditorOpenOptionsHint?,
        ): EditorComposite? {
          if (file === second) {
            created = assertThatNotNull(manager.getComposite(first))
            Disposer.register(created, Disposable { disposals.incrementAndGet() })
            throw CancellationException("Cancel the restore after the first composite")
          }
          return null
        }
      }, LoadingOrder.FIRST, disposable,
    )
    try {
      assertFailsWith<CancellationException> { manager.mainSplitters.restoreEditors(state) }
      assertThat(created).isNotNull()
      assertThat(disposals.get()).isEqualTo(1)
      withContext(Dispatchers.EDT) {
        assertThat(manager.getComposite(first)).isNull()
        assertThat(manager.getComposite(second)).isNull()
      }
    }
    finally {
      withContext(NonCancellable + Dispatchers.EDT) {
        created?.let { Disposer.dispose(it) }
      }
    }
  }

  @Test
  fun testRestoredCompositeIsMarked(): Unit = timeoutRunBlocking {
    val selectedFile = LightVirtualFile("selected.txt", PlainTextFileType.INSTANCE, "selected")
    val other = LightVirtualFile("other.txt", PlainTextFileType.INSTANCE, "other")
    val opened = LightVirtualFile("opened.txt", PlainTextFileType.INSTANCE, "opened")
    val state = createRestoreState(selectedFile, other)
    try {
      manager.mainSplitters.createTestEditors(state)
      withContext(Dispatchers.EDT) {
        assertThat(manager.getComposite(selectedFile)?.isRestoredOnStartup).isTrue()
      }
      manager.open(EditorOpenRequest(opened, EditorTabActivation.SELECT))
      withContext(Dispatchers.EDT) {
        assertThat(manager.getComposite(opened)?.isRestoredOnStartup).isFalse()
      }
    }
    finally {
      withContext(Dispatchers.EDT) {
        manager.closeFile(opened)
        manager.closeFile(other)
        manager.closeFile(selectedFile)
      }
    }
  }

  @Test
  fun testCompositeOfNewWindowEndsWithItsSplittersScope(): Unit = timeoutRunBlocking {
    val file = LightVirtualFile("window.txt", PlainTextFileType.INSTANCE, "window")
    val composite = openInNewWindow(file)
    withContext(Dispatchers.EDT) {
      try {
        val splitters = manager.getAllSplitters().single { it.isFloating }
        splitters.coroutineScope.cancel()
        assertThat(composite.isDisposed()).isTrue()
      }
      finally {
        manager.closeFile(file)
        // the close can leave the composite of a cancelled tree
        Disposer.dispose(composite)
      }
    }
  }

  @Test
  fun testDisposedDockContainerCancelsItsComposites(): Unit = timeoutRunBlocking {
    val file = LightVirtualFile("window.txt", PlainTextFileType.INSTANCE, "window")
    val composite = openInNewWindow(file)
    withContext(Dispatchers.EDT) {
      try {
        val splitters = manager.getAllSplitters().single { it.isFloating }
        val container = DockManager.getInstance(project).containers.single { it.containerComponent === splitters }
        Disposer.dispose(container as Disposable)
        assertThat(composite.isDisposed()).isTrue()
      }
      finally {
        manager.closeFile(file)
        // the close can leave the composite of a cancelled tree
        Disposer.dispose(composite)
      }
    }
  }

  private suspend fun openInNewWindow(file: VirtualFile): EditorComposite {
    val request = FileEditorOpenRequest.defaults().withOpenMode(FileEditorOpenMode.NEW_WINDOW)
    return manager.openFile(file, request) as EditorComposite
  }
}
