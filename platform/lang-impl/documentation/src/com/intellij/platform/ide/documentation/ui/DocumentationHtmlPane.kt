// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.documentation.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.intellij.codeInsight.documentation.DocumentationEditorPane
import com.intellij.codeInsight.documentation.DocumentationLinkHandler
import com.intellij.lang.documentation.ide.actions.PRIMARY_GROUP_ID
import com.intellij.lang.documentation.ide.actions.backForwardActions
import com.intellij.lang.documentation.ide.impl.DocumentationBrowser
import com.intellij.lang.documentation.ide.ui.DocumentationBrowserHost
import com.intellij.lang.documentation.ide.ui.UISnapshot
import com.intellij.lang.documentation.ide.ui.UIState
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.util.Disposer
import com.intellij.platform.compose.swing.modifier.actionShortcuts
import com.intellij.platform.compose.swing.widthBasedLayout
import com.intellij.ui.PopupHandler
import com.intellij.util.ui.EDT
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.accessibility.ScreenReader
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.compose.swing.components.layout.ScrollState
import org.jetbrains.compose.swing.components.modifier.listener.hyperlinkListener
import org.jetbrains.compose.swing.components.style.EditorPanes
import org.jetbrains.compose.swing.components.style.TextStyleScope
import org.jetbrains.compose.swing.components.style.highlights
import org.jetbrains.compose.swing.components.text.TextRange
import org.jetbrains.compose.swing.foundation.layout.ConstrainedScope
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.listener.mouseListener
import org.jetbrains.compose.swing.modifier.listener.mouseMotionListener
import org.jetbrains.compose.swing.modifier.listener.propertyChangeListener
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.ComponentStyleScope
import org.jetbrains.compose.swing.style.SwingStyle
import org.jetbrains.compose.swing.style.SwingStyleKind
import org.jetbrains.compose.swing.style.nestingStyleKind
import org.jetbrains.compose.swing.style.styleable
import java.awt.Component
import java.awt.Rectangle
import javax.swing.JComponent
import javax.swing.JEditorPane
import javax.swing.event.HyperlinkEvent
import javax.swing.text.JTextComponent

@Composable
@ApiStatus.Internal
context(scope: ConstrainedScope)
fun DocumentationHtmlPane(
  browser: DocumentationBrowser,
  page: RenderedPage,
  fontSize: DocumentationFontSizeModel,
  scrollState: ScrollState,
  modifier: SwingModifier = SwingModifier,
  style: SwingStyle<TextStyleScope> = SwingStyle,
  isPopup: Boolean = false,
  topPadding: Int = 0,
  shortcuts: List<AnAction> = emptyList(),
  searchPattern: String = "",
  searchMatches: SearchMatches = SearchMatches.NONE,
  onSearchMatchesChange: (SearchMatches) -> Unit = {},
  onDefinitionToggleBoundsChange: (Rectangle?) -> Unit = {},
) {
  val currentImageResolver by rememberUpdatedState(page.imageResolver)
  val currentFontSize by fontSize.updates.collectAsState()
  val paneActions = remember { linkActions() + backForwardActions() }
  val backLinkHover = remember(browser) { BackLinkHover() }
  var highlightedLink by remember(browser) { mutableIntStateOf(-1) }
  val selectedOffset = searchMatches.offsets.getOrNull(searchMatches.selected) ?: -1
  val searchPainter = remember(selectedOffset) { SearchHighlighterPainter(selectedOffset) }
  val searchRanges = searchMatches.offsets.map { TextRange(it, it + searchMatches.length) }

  DisposableEffect(browser, scrollState) {
    val host = DocumentationBrowserHost {
      EDT.assertIsEdt()
      val viewRect = Rectangle(scrollState.x, scrollState.y, scrollState.extentWidth, scrollState.extentHeight)
      PaneSnapshot(viewRect, highlightedLink)
    }
    browser.host = host
    onDispose {
      if (browser.host === host) {
        browser.host = null
      }
    }
  }

  key(browser) {
    SwingNode(
      factory = {
        ConstrainableDocumentationPane(browser) { currentImageResolver?.resolveImage(it) }
      },
      modifier = modifier
        .widthBasedLayout()
        .actionShortcuts(paneActions + shortcuts)
        .hyperlinkListener { event ->
          if (event.eventType == HyperlinkEvent.EventType.ACTIVATED) activateLink(browser, event)
        }
        .mouseListener(DocumentationContextMenu)
        .mouseListener(backLinkHover)
        .mouseMotionListener(backLinkHover)
        .propertyChangeListener<JTextComponent>("document") { backLinkHover.reset(this) }
        .propertyChangeListener(DocumentationEditorPane.HIGHLIGHTED_LINK_PROPERTY) { highlightedLink = it.newValue as Int }
        .propertyChangeListener(SEARCH_MATCHES_PROPERTY) { onSearchMatchesChange(it.newValue as SearchMatches) }
        .propertyChangeListener(DEFINITION_TOGGLE_BOUNDS_PROPERTY) { onDefinitionToggleBoundsChange(it.newValue as Rectangle?) }
        .styleable(DocumentationPaneKind) {
          with(style) { applyStyle() }
          highlights(searchRanges, searchPainter)
        },
      update = {
        set(fontSize) { fontSizeModel = it }
        set(isPopup) { setInPopup(it) }
        set(topPadding) { this.topPadding = it }
        set(page.contentLayout) { contentLayout = it }
        set(page.html) { text = it }
        set(page.customFontSize) { customFontSize = it }
        set(currentFontSize) { documentationFontSize = it }
        set(searchPattern) { this.searchPattern = it }
        set(searchMatches.selected) { selectedSearchMatch = it }
        set(page) { applyUIState(it.uiState, scrollState) }
      },
      onRelease = { Disposer.dispose(this) },
    )
  }
}

private val DocumentationPaneKind: SwingStyleKind<TextStyleScope, Unit> =
  nestingStyleKind({ base, _ -> object : TextStyleScope, ComponentStyleScope by base {} }) {
    applyNestedStyle(EditorPanes)
  }

private fun linkActions(): List<AnAction> = DocumentationLinkHandler.createLinkActions { event ->
  (event.getData(PlatformCoreDataKeys.CONTEXT_COMPONENT) as? ConstrainableDocumentationPane)?.linkHandler
}

private fun activateLink(browser: DocumentationBrowser, event: HyperlinkEvent) {
  val href = event.description ?: return
  if (href == BACK_LINK) {
    if (browser.history.canBackward()) browser.history.backward()
  }
  else if (href.startsWith("#")) {
    UIUtil.scrollToReference(event.source as JEditorPane, href.removePrefix("#"))
  }
  else {
    browser.handleLink(href)
  }
}

private fun ConstrainableDocumentationPane.applyUIState(uiState: UIState?, scrollState: ScrollState) {
  when (uiState) {
    null -> Unit
    UIState.Reset -> {
      scrollState.revealRect(Rectangle())
      if (ScreenReader.isActive()) {
        caretPosition = 0
      }
    }
    is UIState.ScrollToAnchor -> {
      UIUtil.scrollToReference(this, uiState.anchor)
    }
    is UIState.RestoreFromSnapshot -> {
      EDT.assertIsEdt()
      val snapshot = uiState.snapshot as? PaneSnapshot
      linkHandler.highlightLink(snapshot?.highlightedLink ?: -1)
      scrollState.revealRect(snapshot?.viewRect ?: Rectangle())
      if (ScreenReader.isActive()) {
        caretPosition = 0
      }
    }
  }
}

private object DocumentationContextMenu : PopupHandler() {
  override fun invokePopup(comp: Component, x: Int, y: Int) {
    val group = ActionUtil.getActionGroup(PRIMARY_GROUP_ID) ?: return
    val popupMenu = ActionManager.getInstance().createActionPopupMenu("documentation.pane.content.menu", group)
    popupMenu.setTargetComponent(comp as JComponent)
    popupMenu.component.show(comp, x, y)
  }
}

private data class PaneSnapshot(val viewRect: Rectangle, val highlightedLink: Int) : UISnapshot
