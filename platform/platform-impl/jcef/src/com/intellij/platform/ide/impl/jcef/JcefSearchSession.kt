// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.impl.jcef

import com.intellij.find.FindManager
import com.intellij.find.FindModel
import com.intellij.find.SearchReplaceComponent
import com.intellij.find.SearchSession
import com.intellij.find.editorHeaderActions.NextOccurrenceAction
import com.intellij.find.editorHeaderActions.PrevOccurrenceAction
import com.intellij.find.editorHeaderActions.ToggleMatchCase
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.IdeFocusManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.cef.browser.CefBrowser
import org.jetbrains.annotations.ApiStatus
import javax.swing.JComponent
import javax.swing.text.JTextComponent

@ApiStatus.Internal
class JcefSearchSession private constructor(
  private val project: Project,
  private val findManager: FindManager,
  private val browser: CefBrowser,
  private val targetComponent: JComponent,
) : SearchSession, SearchReplaceComponent.Listener, FindModel.FindModelObserver {
  companion object {
    suspend fun create(project: Project, browser: CefBrowser, targetComponent: JComponent): JcefSearchSession {
      // preload it before we hit it on EDT in the constructor
      val findManager = withContext(Dispatchers.Default) { project.serviceAsync<FindManager>() }
      // JcefSearchSession requires EDT context to update actions in SearchReplaceComponent.updateBindingsActionsAndFocus
      return withContext(Dispatchers.EDT) {
        JcefSearchSession(project, findManager, browser, targetComponent)
      }
    }
  }

  private val findModel: FindModel = createFindModel()
  private val searchComponent: SearchReplaceComponent = createSearchComponent()

  override fun getFindModel(): FindModel = findModel
  override fun getComponent(): SearchReplaceComponent = searchComponent

  override fun hasMatches(): Boolean = searchComponent.isVisible && searchComponent.searchTextComponent.text.isNotEmpty()

  override fun searchForward() {
    addTextToRecent()
    search(findModel, true)
  }

  override fun searchBackward() {
    addTextToRecent()
    search(findModel, false)
  }

  private fun addTextToRecent() {
    val textComponent = searchComponent.searchTextComponent
    val text = textComponent.text
    if (text.isNotBlank()) {
      searchComponent.addTextToRecent(textComponent)
    }
  }

  private fun search(model: FindModel, forward: Boolean) {
    val stringToFind = model.stringToFind
    if (stringToFind.isNotEmpty()) {
      browser.find(stringToFind, forward, model.isCaseSensitive, true)
    }
  }

  fun showSearchBar() {
    searchComponent.isVisible = true
    searchComponent.requestFocusInTheSearchFieldAndSelectContent(project)
  }

  override fun close() {
    searchComponent.isVisible = false
    browser.stopFinding(true)
    IdeFocusManager.getInstance(project).requestFocus(targetComponent, false)
  }

  override fun findModelChanged(findModel: FindModel) {
    val stringToFind = findModel.stringToFind

    searchComponent.update(stringToFind, "", false, findModel.isMultiline)

    if (stringToFind.isEmpty()) {
      browser.stopFinding(true)
    }
    else {
      search(findModel, true)
    }
  }

  override fun searchFieldDocumentChanged() {
    findModel.stringToFind = searchComponent.searchTextComponent.text
  }

  private fun createFindModel(): FindModel {
    val model = FindModel()
    model.copyFrom(findManager.findInFileModel)
    model.addObserver(this)
    return model
  }

  private fun createSearchComponent(): SearchReplaceComponent {
    val component = SearchReplaceComponent
      .buildFor(project, targetComponent, this)
      .addExtraSearchActions(
        ToggleMatchCase(),
        PrevOccurrenceAction(),
        NextOccurrenceAction(),
      )
      .withMaximizeLeftPanelOnResize()
      .withCloseAction { close() }
      .build()

    component.isVisible = false
    component.addListener(this)
    registerTextComponentActionShortcuts(component.searchTextComponent)

    return component
  }

  private fun registerTextComponentActionShortcuts(component: JTextComponent) {
    val actionManager = ActionManager.getInstance()
    val actions = listOf(
      IdeActions.ACTION_EDITOR_COPY,
      IdeActions.ACTION_EDITOR_CUT,
      IdeActions.ACTION_EDITOR_PASTE,
      IdeActions.ACTION_SELECT_ALL,
      IdeActions.ACTION_UNDO,
      IdeActions.ACTION_REDO,
    ).mapNotNull(actionManager::getAction)

    actions.forEach { it.registerCustomShortcutSet(component, null) }
  }
}
