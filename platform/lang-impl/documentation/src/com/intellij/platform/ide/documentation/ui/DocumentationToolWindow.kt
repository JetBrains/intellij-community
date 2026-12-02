// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.documentation.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.intellij.codeInsight.documentation.DocumentationHtmlUtil
import com.intellij.codeInsight.hint.LineTooltipRenderer
import com.intellij.lang.documentation.ide.impl.DocumentationBrowser
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.platform.compose.swing.components.PageSwitcher
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.jetbrains.compose.swing.components.layout.rememberScrollState
import org.jetbrains.compose.swing.foundation.graphics.RectangleShape
import org.jetbrains.compose.swing.foundation.graphics.background
import org.jetbrains.compose.swing.foundation.layout.Column
import org.jetbrains.compose.swing.foundation.layout.fillMaxWidth
import org.jetbrains.compose.swing.foundation.layout.padding
import org.jetbrains.compose.swing.foundation.layout.widthIn
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.interaction.rememberFocusRequester
import org.jetbrains.compose.swing.modifier.listener.mouseWheelListener
import org.jetbrains.compose.swing.style.background
import org.jetbrains.compose.swing.style.border
import org.jetbrains.compose.swing.style.opaque
import java.awt.Color

@Composable
internal fun DocumentationToolWindow(
  browser: DocumentationBrowser,
  background: Color,
  modifier: SwingModifier = SwingModifier,
  findRequests: Flow<Unit> = emptyFlow(),
  propagateSizeChanges: Boolean = false,
) {
  val fontSize = remember(browser) { DocumentationFontSizeModel() }
  val pageState = rememberDocumentationPage(browser, isPopup = false)
  val page = pageState.page
  val scrollState = rememberScrollState()
  val searchFocusRequester = rememberFocusRequester()
  var searchActive by remember(browser) { mutableStateOf(false) }
  var searchPattern by remember(browser) { mutableStateOf("") }
  var searchMatches by remember(browser) { mutableStateOf(SearchMatches.NONE) }
  val navigationActions = remember(browser) {
    searchNavigationActions({ searchMatches }) { searchMatches = searchMatches.copy(selected = it) }
  }
  val navigationGroup = remember(navigationActions) { DefaultActionGroup(navigationActions) }

  LaunchedEffect(findRequests) {
    findRequests.collect {
      searchActive = true
      searchFocusRequester.requestFocus()
    }
  }

  val showPageSwitcher = pageState.pageCount > 1

  Column(modifier.background(background, RectangleShape)) {
    if (searchActive) {
      DocumentationSearchBar(
        pattern = searchPattern,
        matches = searchMatches,
        navigationGroup = navigationGroup,
        focusRequester = searchFocusRequester,
        onPatternChange = { searchPattern = it },
        onSelect = { searchMatches = searchMatches.copy(selected = it) },
        onClose = {
          searchActive = false
          searchPattern = ""
        },
      )
    }

    if (showPageSwitcher) {
      PageSwitcher(
        pageIndex = pageState.pageIndex,
        pageCount = pageState.pageCount,
        onPageChange = pageState.selectPage,
        modifier = SwingModifier.padding(
          start = JBUI.scale(DocumentationHtmlUtil.contentOuterPadding - 4),
          top = JBUI.scale(DocumentationHtmlUtil.spaceBeforeParagraph),
          end = JBUI.scale(DocumentationHtmlUtil.contentOuterPadding - 4),
        ),
      )
    }

    WrappingScrollPane(
      modifier = SwingModifier
        .fillMaxWidth()
        .weight(1f)
        .mouseWheelListener { handleFontSizeWheel(fontSize, it) },
      style = {
        border(JBUI.Borders.empty())
        opaque(false)
      },
      viewportStyle = {
        background(background)
        opaque(true)
      },
      state = scrollState,
      propagateSizeChanges = propagateSizeChanges,
    ) {
      Column {
        DocumentationHtmlPane(
          browser = browser,
          page = page,
          fontSize = fontSize,
          scrollState = scrollState,
          modifier = SwingModifier.fillMaxWidth(),
          style = { opaque(false) },
          topPadding = if (showPageSwitcher) 0 else DocumentationHtmlUtil.contentOuterPadding - DocumentationHtmlUtil.spaceBeforeParagraph,
          shortcuts = if (searchActive) navigationActions else emptyList(),
          searchPattern = searchPattern,
          searchMatches = searchMatches,
          onSearchMatchesChange = { searchMatches = it },
        )

        if (page.locationText != null) {
          DocumentationLocationLabel(
            locationText = page.locationText,
            icon = page.locationIcon,
            modifier = SwingModifier
              .padding(
                start = JBUI.scale(LineTooltipRenderer.CONTENT_PADDING),
                top = JBUI.scale(DocumentationHtmlUtil.spaceBeforeParagraph),
                end = JBUI.scale(DocumentationHtmlUtil.contentOuterPadding),
                bottom = JBUI.scale(2 + DocumentationHtmlUtil.contentOuterPadding),
              )
              .fillMaxWidth()
              .widthIn(max = 0),
          )
        }
      }
    }
  }
}
