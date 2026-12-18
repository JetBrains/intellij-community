// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl

import com.intellij.codeInsight.multiverse.EditorContextManager
import com.intellij.codeInsight.multiverse.SingleEditorContext
import com.intellij.codeInsight.multiverse.defaultContext
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ex.EditorSettingsExternalizable
import com.intellij.openapi.editor.ex.util.EmptyEditorHighlighter
import com.intellij.openapi.editor.highlighter.HighlighterClient
import com.intellij.openapi.editor.markup.InspectionWidgetActionProvider
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.project.Project
import com.intellij.testFramework.LeakHunter
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
internal class FailedEditorConstructionTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val project get() = projectFixture.get()

  @Test
  fun `a failed construction disposes the editor`(): Unit = timeoutRunBlocking {
    val highlighter = FailingHighlighter()
    withContext(Dispatchers.EDT) {
      failEditorConstruction(project, highlighter)
    }
    assertTrue(highlighter.failedEditor.isDisposed)
  }

  @Test
  fun `a queued context update skips a disposed editor`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val factory = EditorFactory.getInstance()
    val document = factory.createDocument("text")
    InspectionWidgetActionProvider.EP_NAME.point.registerExtension(object : InspectionWidgetActionProvider {
      override fun createAction(editor: Editor): AnAction? {
        if (editor.document !== document) return null
        val event = EditorContextManager.ChangeEvent(editor, SingleEditorContext(defaultContext()))
        project.messageBus.syncPublisher(EditorContextManager.topic).editorContextsChanged(event)
        throw CancellationException("Cancel editor construction after the context change")
      }
    }, LoadingOrder.FIRST, disposable)
    withContext(Dispatchers.EDT) {
      assertThrows(CancellationException::class.java) { factory.createEditor(document, project) }
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }
  }

  @Test
  fun `a failed construction leaves no reference to the editor`() {
    val document = timeoutRunBlocking {
      withContext(Dispatchers.EDT) {
        failEditorConstruction(project, FailingHighlighter())
      }
    }
    LeakHunter.checkLeak(LeakHunter.allRoots(), EditorImpl::class.java) { it.document === document }
  }

  @Test
  fun `a global setting change skips the editor of a failed construction`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      failEditorConstruction(project, FailingHighlighter())
      val settings = EditorSettingsExternalizable.getInstance()
      val camelWords = settings.isCamelWords
      try {
        settings.isCamelWords = !camelWords
      }
      finally {
        settings.isCamelWords = camelWords
      }
    }
  }
}

/**
 * Creates a main editor with [highlighter], expects the constructor to fail, and returns the document of the editor.
 */
private fun failEditorConstruction(project: Project, highlighter: FailingHighlighter): Document {
  val factory = EditorFactory.getInstance() as EditorFactoryImpl
  val document = factory.createDocument("text")
  assertThrows(HighlighterFailure::class.java) {
    factory.createMainEditor(document, project, LightVirtualFile("failed.txt", "text"), highlighter, null)
  }
  return document
}

/**
 * A highlighter that fails when the editor sets its text. It keeps the editor of the failed construction.
 */
private class FailingHighlighter : EmptyEditorHighlighter() {
  lateinit var failedEditor: EditorImpl
    private set

  override fun setEditor(editor: HighlighterClient) {
    super.setEditor(editor)
    failedEditor = editor as EditorImpl
  }

  override fun setText(text: CharSequence) {
    throw HighlighterFailure()
  }
}

private class HighlighterFailure : RuntimeException("The test highlighter fails on the text")
