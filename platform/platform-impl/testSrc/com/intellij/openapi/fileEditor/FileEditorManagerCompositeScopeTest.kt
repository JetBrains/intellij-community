// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.fileEditor.ex.FileEditorWithProvider
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorCompositeProvider
import com.intellij.openapi.fileEditor.impl.FileEditorOpenOptionsHint
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.compositeScopeFor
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.entry
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds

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
  fun testFailedRestoreReleasesTheComposite(): Unit = timeoutRunBlocking {
    val first = LightVirtualFile("first.txt", PlainTextFileType.INSTANCE, "first")
    val second = LightVirtualFile("second.txt", PlainTextFileType.INSTANCE, "second")
    val third = LightVirtualFile("third.txt", PlainTextFileType.INSTANCE, "third")
    val state = createRestoreState(first, second, third)
    val created = mutableListOf<EditorComposite>()
    val disposals = mutableMapOf<VirtualFile, AtomicInteger>()
    ExtensionPointName.create<EditorCompositeProvider>("com.intellij.editorCompositeProvider").point.registerExtension(
      object : EditorCompositeProvider {
        override fun createComposite(
          project: Project,
          file: VirtualFile,
          fileEntry: FileEntry?,
          hint: FileEditorOpenOptionsHint?,
        ): EditorComposite? {
          if (file === third) {
            for (restored in listOf(first, second)) {
              val composite = assertThatNotNull(manager.getComposite(restored))
              assertThat(composite.isRestoredOnStartup).isTrue()
              val count = AtomicInteger()
              disposals[restored] = count
              Disposer.register(composite, Disposable { count.incrementAndGet() })
              created.add(composite)
            }
            throw CancellationException("Cancel the restore after two composites")
          }
          return null
        }
      }, LoadingOrder.FIRST, disposable,
    )
    try {
      assertFailsWith<CancellationException> { manager.mainSplitters.restoreEditors(state) }
      assertThat(created).hasSize(2)
      assertThat(disposals.mapValues { it.value.get() }).containsOnly(entry(first, 1), entry(second, 1))
      withContext(Dispatchers.EDT) {
        assertThat(manager.getComposite(first)).isNull()
        assertThat(manager.getComposite(second)).isNull()
        assertThat(manager.getComposite(third)).isNull()
        assertThat(manager.openFiles).isEmpty()
      }
    }
    finally {
      withContext(NonCancellable + Dispatchers.EDT) {
        created.forEach { Disposer.dispose(it) }
      }
    }
  }

  @Test
  fun testProviderWithNoWindowCreatesTheComposite(): Unit = timeoutRunBlocking {
    val provided = LightVirtualFile("provided.txt", PlainTextFileType.INSTANCE, "provided")
    val created = mutableListOf<EditorComposite>()
    ExtensionPointName.create<EditorCompositeProvider>("com.intellij.editorCompositeProvider").point.registerExtension(
      object : EditorCompositeProvider {
        override fun createComposite(
          project: Project,
          file: VirtualFile,
          fileEntry: FileEntry?,
          hint: FileEditorOpenOptionsHint?,
        ): EditorComposite? {
          if (file !== provided) {
            return null
          }
          val textEditorProvider = TextEditorProvider.getInstance()
          val editor = FileEditorWithProvider(textEditorProvider.createEditor(project, file), textEditorProvider)
          val composite = manager.createCompositeInstance(
            file = file,
            model = manager.createPrecomputedCompositeModelByProvidedList(listOf(editor)),
            coroutineScope = compositeScopeFor(project, "EditorComposite(file=${file.name})"),
          )
          composite?.initDeferred?.complete(Unit)
          composite?.let { created.add(it) }
          return composite
        }
      }, LoadingOrder.FIRST, disposable,
    )
    try {
      manager.open(EditorOpenRequest(provided, EditorTabActivation.SELECT))
      withContext(Dispatchers.EDT) {
        assertThat(created).hasSize(1)
        assertThat(manager.getComposite(provided)).isSameAs(created.single())
      }
    }
    finally {
      withContext(NonCancellable + Dispatchers.EDT) {
        manager.closeFile(provided)
      }
    }
  }

  @Test
  fun testBlockingOpenOfPrecomputedCompositePublishesFileOpened(): Unit = timeoutRunBlocking {
    val provided = LightVirtualFile("precomputed.txt", PlainTextFileType.INSTANCE, "precomputed")
    ExtensionPointName.create<EditorCompositeProvider>("com.intellij.editorCompositeProvider").point.registerExtension(
      object : EditorCompositeProvider {
        override fun createComposite(
          project: Project,
          file: VirtualFile,
          fileEntry: FileEntry?,
          hint: FileEditorOpenOptionsHint?,
        ): EditorComposite? {
          if (file !== provided) {
            return null
          }
          // the sync composite of the split mode frontend: the editors exist, the init is not started
          val textEditorProvider = TextEditorProvider.getInstance()
          val editor = FileEditorWithProvider(textEditorProvider.createEditor(project, file), textEditorProvider)
          return manager.createCompositeInstance(
            file = file,
            model = manager.createPrecomputedCompositeModelByProvidedList(listOf(editor)),
            coroutineScope = compositeScopeFor(project, "EditorComposite(file=${file.name})"),
          )
        }
      }, LoadingOrder.FIRST, disposable,
    )
    val fileOpened = CompletableDeferred<Unit>()
    project.messageBus.connect(disposable).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun fileOpened(source: FileEditorManager, file: VirtualFile) {
        if (file === provided) {
          fileOpened.complete(Unit)
        }
      }
    })
    try {
      val composite = withContext(Dispatchers.EDT) {
        manager.openBlocking(EditorOpenRequest(provided, EditorTabActivation.SELECT))
      }
      assertThat(composite).isInstanceOf(EditorComposite::class.java)
      assertThat(withTimeoutOrNull(5.seconds) { fileOpened.await() }).describedAs("fileOpened of the precomputed composite").isNotNull()
      assertThat((composite as EditorComposite).initDeferred.isCompleted).isTrue()
    }
    finally {
      withContext(NonCancellable + Dispatchers.EDT) {
        manager.closeFile(provided)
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
