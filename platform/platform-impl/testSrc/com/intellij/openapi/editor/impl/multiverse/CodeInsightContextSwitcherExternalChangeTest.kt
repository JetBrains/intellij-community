// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.multiverse

import com.intellij.codeInsight.multiverse.CodeInsightContextManager
import com.intellij.codeInsight.multiverse.EditorContextManager
import com.intellij.codeInsight.multiverse.SingleEditorContext
import com.intellij.idea.TestFor
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.ui.popup.ListPopup
import com.intellij.openapi.util.Disposer
import com.intellij.platform.util.coroutines.childScope
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.editorFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.ui.popup.PopupFactoryImpl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
@TestApplication
internal class CodeInsightContextSwitcherExternalChangeTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
    private val moduleAFixture: TestFixture<Module> = projectFixture.moduleFixture("moduleA")
    private val moduleBFixture: TestFixture<Module> = projectFixture.moduleFixture("moduleB")
  }

  // a file with one context: the root belongs to moduleA only
  private val soloRootFixture = moduleAFixture.sourceRootFixture()
  private val soloFileFixture = soloRootFixture.psiFileFixture("Solo.txt", "")
  private val soloEditorFixture = soloFileFixture.editorFixture()

  private val project: Project get() = projectFixture.get()

  @Test
  @TestFor(issues = ["RUST-21910"])
  fun `switcher shows both contexts when an external change arrives during the context refresh`() = timeoutRunBlocking(30.seconds) {
    val editor = soloEditorFixture.get()
    val file = soloFileFixture.get().virtualFile
    val root = soloRootFixture.get().virtualFile
    val moduleB = moduleBFixture.get()
    // The virtual time controls when the switcher samples an editor event.
    val dispatcher = StandardTestDispatcher()
    val scheduler = dispatcher.scheduler
    val switcherScope = childScope("switcher", dispatcher)
    val switcher = withContext(Dispatchers.EDT) { CodeInsightContextSwitcher(editor, project, file, switcherScope) }
    try {
      waitUntil("the popup must list one module") {
        scheduler.runCurrent()
        popupItemTexts(switcher) == listOf("moduleA")
      }

      // The write lock keeps the refresh of the contexts from reading. The editor event below plays the role of the
      // refresh's own getEditorContexts call. Its sampled echo cancels the refresh while the refresh is still waiting.
      withContext(Dispatchers.EDT) {
        ApplicationManager.getApplication().runWriteAction(Runnable {
          ModuleRootModificationUtil.updateModel(moduleB) { model -> model.addContentEntry(root).addSourceFolder(root, false) }
          scheduler.runCurrent() // starts the refresh
          val context = CodeInsightContextManager.getInstance(project).getCodeInsightContexts(file).first()
          EditorContextManager.getInstance(project).setEditorContext(editor, SingleEditorContext(context))
          scheduler.advanceTimeBy(200.milliseconds) // longer than the sample period, so the echo reaches the switcher
        })
      }

      waitUntil("the popup must list both modules") {
        scheduler.runCurrent()
        popupItemTexts(switcher) == listOf("moduleA", "moduleB")
      }
    }
    finally {
      withContext(Dispatchers.EDT) {
        Disposer.dispose(switcher)
        ModuleRootModificationUtil.updateModel(moduleB) { model ->
          val entry = model.contentEntries.firstOrNull { it.file == root } ?: return@updateModel
          model.removeContentEntry(entry)
        }
      }
      waitUntil("the coroutines of the switcher must complete") {
        scheduler.runCurrent()
        switcherScope.coroutineContext.job.isCompleted
      }
    }
  }

  private suspend fun popupItemTexts(switcher: CodeInsightContextSwitcher): List<String> = withContext(Dispatchers.EDT) {
    val event = TestActionEvent.createTestEvent(switcher, SimpleDataContext.getProjectContext(project))
    val popup = switcher.createPopup(event) as ListPopup
    try {
      popup.listStep.values.filterIsInstance<PopupFactoryImpl.ActionItem>().map { it.text }
    }
    finally {
      Disposer.dispose(popup)
    }
  }
}
