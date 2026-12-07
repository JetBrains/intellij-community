// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.impl.jcef

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.find.FindManager
import com.intellij.find.FindModel
import com.intellij.find.SearchReplaceComponent
import com.intellij.find.SearchSession
import com.intellij.find.editorHeaderActions.NextOccurrenceAction
import com.intellij.find.editorHeaderActions.PrevOccurrenceAction
import com.intellij.find.editorHeaderActions.ToggleMatchCase
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.ui.jcef.JBCefBrowser
import com.intellij.ui.jcef.executeJavaScript
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.cef.browser.CefBrowser
import org.intellij.lang.annotations.Language
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import javax.swing.JComponent
import javax.swing.text.JTextComponent

@ApiStatus.Internal
class JcefSearchSession private constructor(
  private val project: Project,
  private val findManager: FindManager,
  private val browser: CefBrowser,
  private val targetComponent: JComponent,
  coroutineScope: CoroutineScope,
  private val pageMatches: suspend (query: String, matchCase: Boolean) -> Boolean,
) : SearchSession, SearchReplaceComponent.Listener, FindModel.FindModelObserver {
  companion object {
    suspend fun create(
      project: Project,
      browser: JBCefBrowser,
      targetComponent: JComponent,
      coroutineScope: CoroutineScope,
    ): JcefSearchSession {
      return create(project, browser.cefBrowser, targetComponent, coroutineScope) { query, matchCase ->
        browser.pageMatches(query, matchCase)
      }
    }

    @VisibleForTesting
    suspend fun create(
      project: Project,
      browser: CefBrowser,
      targetComponent: JComponent,
      coroutineScope: CoroutineScope,
      pageMatches: suspend (query: String, matchCase: Boolean) -> Boolean,
    ): JcefSearchSession {
      // preload it before we hit it on EDT in the constructor
      val findManager = withContext(Dispatchers.Default) { project.serviceAsync<FindManager>() }
      // JcefSearchSession requires EDT context to update actions in SearchReplaceComponent.updateBindingsActionsAndFocus
      return withContext(Dispatchers.EDT) {
        JcefSearchSession(project, findManager, browser, targetComponent, coroutineScope, pageMatches)
      }
    }
  }

  private val matchUpdates = Channel<Unit>(Channel.CONFLATED)
  private var pageHasMatches = false
  private val findModel: FindModel = createFindModel()
  private val searchComponent: SearchReplaceComponent = createSearchComponent()

  init {
    registerCloseOnEscape()
    coroutineScope.launch(Dispatchers.EDT) {
      matchUpdates.receiveAsFlow().collectLatest { showMatches() }
    }
  }

  override fun getFindModel(): FindModel = findModel
  override fun getComponent(): SearchReplaceComponent = searchComponent

  override fun hasMatches(): Boolean = searchComponent.isVisible && pageHasMatches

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
    updateMatches()
  }

  fun updateMatches() {
    matchUpdates.trySend(Unit)
  }

  private suspend fun showMatches() {
    if (!searchComponent.isVisible) return
    val query = findModel.stringToFind
    pageHasMatches = query.isNotEmpty() && try {
      pageMatches(query, findModel.isCaseSensitive)
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      LOG.warn("Failed to find matches in the page", e)
      true
    }
    if (pageHasMatches || query.isEmpty()) {
      searchComponent.setRegularBackground()
    }
    else {
      searchComponent.setNotFoundBackground()
    }
    searchComponent.updateActions()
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
    updateMatches()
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

  private fun registerCloseOnEscape() {
    object : DumbAwareAction() {
      override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

      override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = searchComponent.isVisible
      }

      override fun actionPerformed(e: AnActionEvent) = close()
    }.registerCustomShortcutSet(KeymapUtil.getActiveKeymapShortcuts(IdeActions.ACTION_EDITOR_ESCAPE), targetComponent)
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

private val LOG = logger<JcefSearchSession>()

private suspend fun JBCefBrowser.pageMatches(query: String, matchCase: Boolean): Boolean {
  return executeJavaScript(pageMatchesScript(query, matchCase)) != "false"
}

@Language("JavaScript")
private fun pageMatchesScript(query: String, matchCase: Boolean): String = """
  const matchCase = $matchCase;
  const fold = text => {
    const folded = (matchCase ? text : text.toUpperCase()).normalize("NFKD");
    return folded.replace(/[\p{M}\s\p{Default_Ignorable_Code_Point}]/gu, "").replace(/[\u2018\u2019]/g, "'").replace(/[\u201C\u201D]/g, '"');
  };
  const parts = [];
  const collect = root => {
    const walker = document.createTreeWalker(root, NodeFilter.SHOW_ELEMENT | NodeFilter.SHOW_TEXT, node =>
      ["script", "style", "noscript", "template"].includes(node.localName) ? NodeFilter.FILTER_REJECT : NodeFilter.FILTER_ACCEPT);
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      if (node.nodeType === Node.TEXT_NODE) parts.push(node.data);
      else if (node.localName === "input" || node.localName === "textarea") parts.push(node.value);
      else if (node.shadowRoot) collect(node.shadowRoot);
      else if (node.contentDocument?.body) collect(node.contentDocument.body);
    }
  };
  const needle = fold(${"\"" + StringUtil.escapeStringCharacters(query) + "\""});
  if (needle.length === 0) return true;
  if (document.body) collect(document.body);
  return fold(parts.join("")).includes(needle);
""".trimIndent()
