// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.xdebugger.impl.evaluate.quick.common

import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseEventArea
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.platform.debugger.impl.ui.evaluate.quick.common.ValueLookupManager
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.editorFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.xdebugger.impl.evaluate.quick.common.ValueHintType.MOUSE_CLICK_HINT
import com.intellij.xdebugger.impl.evaluate.quick.common.ValueHintType.MOUSE_OVER_HINT
import com.intellij.xdebugger.impl.settings.DataViewsConfigurableUi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.concurrency.AsyncPromise
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Point
import java.awt.event.MouseEvent
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities

@TestApplication
@RegistryKey(key = DataViewsConfigurableUi.DEBUGGER_VALUE_TOOLTIP_AUTO_SHOW_KEY, value = "true")
internal class ValueLookupManagerTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val editor by projectFixture.moduleFixture().sourceRootFixture().psiFileFixture("value.txt", "value").editorFixture()
  private val manager by lazy { ValueLookupManager(projectFixture.get()) }

  @Test
  fun `pending click keeps priority over hover until the EDT processes its result`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val handler = HintHandler()
      manager.startListening(handler)
      val event = mouseEvent(editor, MouseEvent.MOUSE_MOVED)
      requestClick(handler)
      handler.completeInBackground(null)

      try {
        manager.mouseMoved(event)
        assertEquals(0, handler.hoverDelayQueries)
        manager.mouseExited(mouseEvent(editor, MouseEvent.MOUSE_EXITED))
        manager.mouseMoved(event)
        assertEquals(1, handler.hoverDelayQueries)
      }
      finally {
        manager.mouseExited(mouseEvent(editor, MouseEvent.MOUSE_EXITED))
      }
    }
  }

  @Test
  fun `queued hover is skipped and the pending click result is delivered on EDT`(): Unit = timeoutRunBlocking {
    val clickHandler = HintHandler()
    val hoverHint = testHint(MOUSE_OVER_HINT)
    val clickHint = testHint(MOUSE_CLICK_HINT)
    withContext(Dispatchers.EDT) {
      requestHover().completeInBackground(hoverHint)
      requestClick(clickHandler)
    }
    flushHintCallbacks()
    assertEquals(0, hoverHint.invocations)

    withContext(Dispatchers.Default) { clickHandler.result.setResult(clickHint) }
    flushHintCallbacks()
    assertEquals(1, clickHint.invocations)
    assertFalse(clickHint.isHintHidden)
  }

  @Test
  fun `queued empty hover result cannot hide a newer click hint`(): Unit = timeoutRunBlocking {
    val clickHint = testHint(MOUSE_CLICK_HINT)
    withContext(Dispatchers.EDT) {
      requestHover().completeInBackground(null)
      requestClick().result.setResult(clickHint)
    }
    flushHintCallbacks()
    assertEquals(1, clickHint.invocations)
    assertFalse(clickHint.isHintHidden)
  }

  @Test
  fun `exiting another editor for the same document preserves a queued click result`(): Unit = timeoutRunBlocking {
    val hint = testHint(MOUSE_CLICK_HINT)
    withContext(Dispatchers.EDT) {
      requestClick().completeInBackground(hint)
      exitOtherEditor()
    }
    flushHintCallbacks()
    assertEquals(1, hint.invocations)
  }

  @Test
  fun `exiting another editor preserves a scheduled hover`(): Unit = timeoutRunBlocking {
    val hint = testHint(MOUSE_OVER_HINT)
    withContext(Dispatchers.EDT) {
      val handler = HintHandler()
      handler.result.setResult(hint)
      manager.startListening(handler)
      manager.mouseMoved(mouseEvent(editor, MouseEvent.MOUSE_MOVED))
      assertEquals(1, handler.hoverDelayQueries)
      exitOtherEditor()
    }
    hint.firstInvocation.await()
    assertEquals(1, hint.invocations)
  }

  private fun testHint(type: ValueHintType) = TestHint(projectFixture.get(), editor, type)

  private fun requestClick(handler: HintHandler = HintHandler()): HintHandler {
    manager.showHint(handler, editor, Point(), null, MOUSE_CLICK_HINT)
    return handler
  }

  private fun requestHover(): HintHandler {
    val handler = HintHandler()
    manager.showHint(handler, editor, Point(), mouseEvent(editor, MouseEvent.MOUSE_MOVED), MOUSE_OVER_HINT)
    return handler
  }

  private fun exitOtherEditor() {
    val factory = EditorFactory.getInstance()
    val otherEditor = factory.createEditor(editor.document, projectFixture.get())
    try {
      manager.mouseExited(mouseEvent(otherEditor, MouseEvent.MOUSE_EXITED))
    }
    finally {
      factory.releaseEditor(otherEditor)
    }
  }

  private fun mouseEvent(editor: Editor, eventId: Int): EditorMouseEvent {
    val mouseEvent = MouseEvent(editor.contentComponent, eventId, 0, 0, 0, 0, 0, false)
    return EditorMouseEvent(editor, mouseEvent, EditorMouseEventArea.EDITING_AREA)
  }

  private suspend fun flushHintCallbacks() {
    val processed = CompletableDeferred<Unit>()
    SwingUtilities.invokeLater { processed.complete(Unit) }
    processed.await()
  }

  private class HintHandler : QuickEvaluateHandler() {
    val result = AsyncPromise<AbstractValueHint>()
    var hoverDelayQueries = 0

    fun completeInBackground(hint: AbstractValueHint?) {
      AppExecutorUtil.getAppExecutorService().submit { result.setResult(hint) }.get(5, TimeUnit.SECONDS)
    }

    override fun createValueHintAsync(project: Project, editor: Editor, point: Point, type: ValueHintType) = CancellableHint(result)
    override fun createValueHint(project: Project, editor: Editor, point: Point, type: ValueHintType) = error("Expected an async request")
    override fun isEnabled(project: Project) = true
    override fun canShowHint(project: Project) = true
    override fun getValueLookupDelay(project: Project): Int {
      hoverDelayQueries++
      return 0
    }
  }

  private class TestHint(project: Project, editor: Editor, type: ValueHintType) :
    AbstractValueHint(project, editor, Point(), type, TextRange(0, 1)) {
    val firstInvocation = CompletableDeferred<Unit>()
    var invocations = 0
      private set

    override fun invokeHint(hideRunnable: Runnable?) {
      assertTrue(SwingUtilities.isEventDispatchThread(), "invokeHint must run on EDT")
      invocations++
      firstInvocation.complete(Unit)
    }

    override fun evaluateAndShowHint() = error("Unexpected evaluation")
  }
}
