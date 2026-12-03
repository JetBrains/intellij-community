// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.searchEverywhere.frontend.ui

import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.platform.searchEverywhere.frontend.SeSearchStatePublisher
import com.intellij.platform.searchEverywhere.frontend.SeTabInfo
import com.intellij.platform.searchEverywhere.frontend.tabs.actions.SeActionsTab
import com.intellij.platform.searchEverywhere.frontend.vm.SeDummyTabVm
import com.intellij.platform.util.coroutines.childScope
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.LeakHunter
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.usageView.UsageInfo
import com.intellij.usages.UsageContextPanel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.Container
import java.awt.event.MouseEvent
import javax.swing.ToolTipManager

/** IJPL-171768: the disposed popup content keeps no preview editor, and the Swing tooltip manager does not keep the content. */
@TestApplication
internal class SePopupContentPaneLeakTest {
  private val projectFixture = projectFixture()
  private val project by projectFixture
  private val psiFile by projectFixture.moduleFixture().sourceRootFixture().psiFileFixture("preview.txt", "preview text")

  @Test
  fun disposedContentKeepsNoPreviewEditor(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val popupScope = childScope("SePopupContentPaneLeakTest")
    try {
      val content = createContent(project, popupScope)
      val document = PsiDocumentManager.getInstance(project).getDocument(psiFile)!!
      val previewPanel = content.descendants().filterIsInstance<UsageContextPanel>().single()
      previewPanel.updateLayout(project, listOf(UsageInfo(psiFile)))
      waitUntil("The preview panel shows no editor") { EditorFactory.getInstance().getEditors(document, project).isNotEmpty() }

      Disposer.dispose(content)

      LeakHunter.checkLeak(content, Editor::class.java) { it.document === document }
    }
    finally {
      popupScope.cancel()
    }
  }

  @Test
  fun toolTipManagerDoesNotKeepDisposedContent(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val popupScope = childScope("SePopupContentPaneLeakTest")
    try {
      val content = createContent(null, popupScope)
      val resultList = content.descendants().filterIsInstance<SeResultJBList<*>>().single()
      resultList.setSize(100, 100)
      resultList.dispatchEvent(MouseEvent(resultList, MouseEvent.MOUSE_ENTERED, System.currentTimeMillis(), 0, 10, 10, 0, false))

      Disposer.dispose(content)

      LeakHunter.checkLeak(ToolTipManager.sharedInstance(), SePopupContentPane::class.java) { it === content }
    }
    finally {
      popupScope.cancel()
    }
  }

  private fun createContent(project: Project?, popupScope: CoroutineScope): SePopupContentPane = SePopupContentPane(
    project = project,
    resizePopupHandler = {},
    closePopupHandler = {},
    searchStatePublisher = SeSearchStatePublisher(),
    coroutineScope = popupScope,
    initialTabs = listOf(SeDummyTabVm(SeActionsTab.ID, SeTabInfo(SeActionsTab.PRIORITY, SeActionsTab.NAME))),
    selectedTabId = SeActionsTab.ID,
    initialSearchText = null,
    selectSearchText = true,
    initPopupExtendedSize = null,
    initialSelectionState = null,
  )
}

private fun Component.descendants(): Sequence<Component> = sequence {
  yield(this@descendants)
  if (this@descendants is Container) {
    for (child in components) {
      yieldAll(child.descendants())
    }
  }
}
