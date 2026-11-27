// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.openapi.command.undo

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runUndoTransparentWriteAction
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.command.impl.UndoManagerImpl
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.impl.CurrentEditorProvider
import com.intellij.openapi.progress.ProgressManager
import com.intellij.java.openapi.command.undo.EditorUndoTestFixture.editorUndoTestFixture
import com.intellij.java.openapi.command.undo.UndoTestFixture.getFileEditor
import com.intellij.openapi.project.Project
import com.intellij.testFramework.executeSomeCoroutineTasksAndDispatchAllInvocationEvents
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.EmptyCoroutineContext

@TestApplication
class UndoReliabilityTestKt {
  private val myFixture by editorUndoTestFixture()

  @Test
  fun `test undo is valid if cancellation happens inside a command`() {
    newCoroutineScope().launch(Dispatchers.EDT) {
      runUndoTransparentWriteAction {
        myFixture.firstEditor.document.insertString(0, "A")
        coroutineContext.cancel()
        myFixture.firstEditor.document.insertString(1, "B")
      }
    }
    runInEdtAndWait {
      executeSomeCoroutineTasksAndDispatchAllInvocationEvents()
    }
    myFixture.checkEditorText("AB")
    myFixture.assertUndoInFirstEditorIsAvailable()
    myFixture.undoFirstEditor()
    myFixture.checkEditorText("")
  }

  @Test
  fun `test undo is valid if cancellation happens during command start`() {
    newCoroutineScope().launch(Dispatchers.EDT) {
      val cancellationInjected = AtomicBoolean(false)
      val cancellationDuringCommandStart = object : CurrentEditorProvider {
        override fun getCurrentEditor(project: Project?): FileEditor? {
          if (cancellationInjected.compareAndSet(false, true)) {
            coroutineContext.cancel()
          }
          ProgressManager.checkCanceled()
          return getFileEditor(myFixture.firstEditor)
        }
      }
      withEditorProvider(cancellationDuringCommandStart) {
        CommandProcessor.getInstance().executeCommand(myFixture.project, {
          runWriteActionAfterCancellationInjected(cancellationInjected) {
            myFixture.firstEditor.document.insertString(0, "A")
          }
        }, "test", null)
      }
    }
    runInEdtAndWait {
      executeSomeCoroutineTasksAndDispatchAllInvocationEvents()
    }
    myFixture.checkEditorText("A")
    myFixture.assertUndoInFirstEditorIsAvailable()
    myFixture.undoFirstEditor()
    myFixture.checkEditorText("")
  }

  private fun runWriteActionAfterCancellationInjected(cancellationInjected: AtomicBoolean, action: () -> Unit) {
    check(cancellationInjected.get()) {
      "cancellation was not injected during command start"
    }
    ProgressManager.getInstance().executeNonCancelableSection {
      ApplicationManager.getApplication().runWriteAction { action.invoke() }
    }
  }

  private fun withEditorProvider(editorProvider: CurrentEditorProvider, task: () -> Unit) {
    val globalUndoManager = UndoManager.getGlobalInstance() as UndoManagerImpl
    globalUndoManager.setOverriddenEditorProvider(editorProvider)
    myFixture.manager.setOverriddenEditorProvider(editorProvider)
    try {
      task.invoke()
    } finally {
      globalUndoManager.setOverriddenEditorProvider(null)
      myFixture.manager.setOverriddenEditorProvider(null)
    }
  }

  private fun newCoroutineScope(): CoroutineScope {
    @Suppress("RAW_SCOPE_CREATION")
    return CoroutineScope(EmptyCoroutineContext)
  }
}
