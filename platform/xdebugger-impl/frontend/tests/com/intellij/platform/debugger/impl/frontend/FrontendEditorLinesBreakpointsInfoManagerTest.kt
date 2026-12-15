// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.debugger.impl.frontend

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.platform.util.coroutines.childScope
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
internal class FrontendEditorLinesBreakpointsInfoManagerTest {
  companion object {
    private val project = projectFixture()
  }

  @Test
  fun `a request during editor release does not keep the map alive`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val scope = childScope("Breakpoint info manager")
    try {
      val manager = FrontendEditorLinesBreakpointsInfoManager(project.get(), scope)
      val job = scope.coroutineContext.job
      job.children.toList().joinAll() // Wait for the initial scan before creating the editor.
      var requested = false
      withContext(Dispatchers.EDT) {
        val factory = EditorFactory.getInstance()
        val editor = factory.createEditor(factory.createDocument(""), project.get())
        try {
          factory.addEditorFactoryListener(object : EditorFactoryListener {
            override fun editorReleased(event: EditorFactoryEvent) {
              if (event.editor != editor) return
              launch(start = CoroutineStart.UNDISPATCHED) {
                requested = true
                manager.getBreakpointsInfoForLine(editor, 0)
              }
            }
          }, disposable)
        }
        finally {
          factory.releaseEditor(editor)
        }
      }
      assertTrue(requested)
      assertFalse(job.children.any { it.isActive }, "The breakpoint map scope is still active after editor release")
    }
    finally {
      scope.cancel()
    }
  }
}
