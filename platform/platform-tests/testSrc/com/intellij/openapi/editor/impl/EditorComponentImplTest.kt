// Copyright 2000-2026 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl

import com.intellij.diagnostic.PluginException
import com.intellij.openapi.application.ThreadingSupport
import com.intellij.openapi.application.impl.TestOnlyThreading
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.NullGraphics2D
import com.intellij.openapi.editor.markup.CustomHighlighterOrder
import com.intellij.openapi.editor.markup.CustomHighlighterRenderer
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Graphics
import java.awt.Rectangle
import java.util.concurrent.atomic.AtomicBoolean

@TestApplication
class EditorComponentImplTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val fixture by editorModelFixture(codeInsightModuleFixture(projectFixture))

  @Test
  fun testPaintComponentSoftlyProhibitsLockAcquisitionByCustomRenderer(): Unit = fixture.runTest {
    initText("abc")
    setEditorVisibleSize(20, 5)

    val rendererInvoked = AtomicBoolean()
    editor.markupModel.addRangeHighlighter(0, 1, HighlighterLayer.ERROR, null, HighlighterTargetArea.EXACT_RANGE).customRenderer =
      CustomHighlighterRenderer { _, _, _ ->
        rendererInvoked.set(true)
        runReadActionBlocking { }
      }

    var error: Throwable? = null
    TestOnlyThreading.releaseTheAcquiredWriteIntentLockThenExecuteActionAndTakeWriteIntentLockBack {
      error = LoggedErrorProcessor.executeAndReturnLoggedError {
        (editor as EditorImpl).contentComponent.paintComponent(NullGraphics2D(Rectangle(0, 0, 100, 100)))
      }

    }

    assertTrue(rendererInvoked.get())
    assertTrue(error is ThreadingSupport.LockAccessDisallowed)
    assertTrue(error?.message?.contains("The Read/Write lock is disallowed during paint") == true)
  }

  @Test
  fun `the paint logs the exception of a custom renderer before the background and continues`(): Unit = fixture.runTest {
    initText("abc")
    setEditorVisibleSize(20, 5)
    addCustomRenderer(CustomHighlighterOrder.BEFORE_BACKGROUND) {
      throw IllegalStateException("test renderer failure")
    }
    val laterRendererInvoked = AtomicBoolean()
    addCustomRenderer(CustomHighlighterOrder.AFTER_TEXT) {
      laterRendererInvoked.set(true)
    }

    val error = LoggedErrorProcessor.executeAndReturnLoggedError {
      (editor as EditorImpl).contentComponent.paintComponent(NullGraphics2D(Rectangle(0, 0, 100, 100)))
    }

    assertTrue(error is PluginException)
    assertTrue(error.cause is IllegalStateException)
    assertTrue(laterRendererInvoked.get())
  }

  private fun EditorModelFixture.addCustomRenderer(order: CustomHighlighterOrder, action: () -> Unit) {
    val highlighter = editor.markupModel.addRangeHighlighter(0, 1, HighlighterLayer.ERROR, null, HighlighterTargetArea.EXACT_RANGE)
    highlighter.customRenderer = object : CustomHighlighterRenderer {
      override fun paint(editor: Editor, highlighter: RangeHighlighter, g: Graphics) {
        action()
      }

      override fun getOrder(): CustomHighlighterOrder = order
    }
  }
}
