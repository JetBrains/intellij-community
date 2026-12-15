// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.fileEditor.history.EditorHistoryManager
import com.intellij.openapi.util.Disposer
import com.intellij.platform.util.coroutines.childScope
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
internal class EditorModelHistoryPreloadTest {
  private val project = projectFixture()

  /** An `editorCreated` listener reads the history on EDT, so the model must load the history before a provider creates an editor. */
  @Test
  fun `history is loaded before a provider creates an editor`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val testProject = project.get()
    val file = LightVirtualFile("history.txt", "text")
    assertThat(testProject.serviceIfCreated<EditorHistoryManager>())
      .describedAs("the test needs a project whose history is not loaded")
      .isNull()

    val historyLoadedOnCreation = CompletableDeferred<Boolean>()
    EditorFactory.getInstance().addEditorFactoryListener(object : EditorFactoryListener {
      override fun editorCreated(event: EditorFactoryEvent) {
        if (event.editor.virtualFile == file) {
          historyLoadedOnCreation.complete(testProject.serviceIfCreated<EditorHistoryManager>() != null)
        }
      }
    }, disposable)

    val editorScope = childScope("editors of the test")
    try {
      val model = createEditorCompositeModel(
        editorPropertyChangeListener = {},
        fileProvider = { file },
        project = testProject,
        coroutineScope = editorScope,
      )
      model.collect {
        checkNotNull(it.createdEditors).claim()
        withContext(Dispatchers.EDT) {
          for (editorWithProvider in it.fileEditorAndProviderList) {
            Disposer.dispose(editorWithProvider.fileEditor)
          }
        }
      }
    }
    finally {
      editorScope.cancel()
    }

    assertThat(historyLoadedOnCreation.await()).isTrue()
  }
}
