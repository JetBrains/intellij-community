// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.documentation.ui

import androidx.compose.runtime.Immutable
import com.intellij.codeInsight.documentation.DocumentationContentLayout
import com.intellij.codeInsight.documentation.DocumentationHintEditorPane
import com.intellij.codeInsight.documentation.DocumentationHtmlUtil
import com.intellij.codeInsight.documentation.DocumentationLinkHandler
import com.intellij.codeInsight.documentation.DocumentationScrollPane
import com.intellij.codeInsight.hint.PopupLayoutConstraints
import com.intellij.lang.documentation.DocumentationImageResolver
import com.intellij.lang.documentation.ide.actions.DOCUMENTATION_FONT_SIZE
import com.intellij.lang.documentation.ide.impl.DocumentationBrowser
import com.intellij.lang.documentation.ide.ui.TOGGLE_EXPANDABLE_DEFINITION
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.options.FontSize
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.ide.documentation.DOCUMENTATION_BROWSER
import com.intellij.ui.WidthBasedLayout
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import org.jetbrains.annotations.ApiStatus
import java.awt.Font
import java.awt.Point
import java.awt.Rectangle
import javax.swing.text.FlowView
import javax.swing.text.View
import javax.swing.text.html.HTML
import kotlin.math.abs

@Immutable
@ApiStatus.Internal
data class SearchMatches(val offsets: List<Int>, val length: Int, val selected: Int) {
  companion object {
    val NONE: SearchMatches = SearchMatches(emptyList(), 0, 0)
  }
}

internal const val SEARCH_MATCHES_PROPERTY: String = "documentation.searchMatches"

internal const val DEFINITION_TOGGLE_BOUNDS_PROPERTY: String = "documentation.definitionToggleBounds"

private fun View.descendants(): Sequence<View> =
  sequenceOf(this) + (0 until viewCount).asSequence().flatMap { getView(it).descendants() }

internal class ConstrainableDocumentationPane(
  val browser: DocumentationBrowser,
  imageResolver: DocumentationImageResolver,
) : DocumentationHintEditorPane(browser.project, DocumentationScrollPane.keyboardActions(), imageResolver),
    WidthBasedLayout,
    UiDataProvider {
  private var packedWidth: Int = -1
  private val packedHeights = HashMap<Int, Int>()
  private var definitionToggleBounds: Rectangle? = null
  private var searchMatches: SearchMatches = SearchMatches.NONE

  val linkHandler: DocumentationLinkHandler = DocumentationLinkHandler.create(this)

  var fontSizeModel: DocumentationFontSizeModel? = null

  var documentationFontSize: FontSize? = null
    set(value) {
      field = value
      updateFont()
    }

  var customFontSize: Float? = null
    set(value) {
      field = value
      isCustomSettingsEnabled = value != null
      updateFont()
    }

  var topPadding: Int = 0
    set(value) {
      field = value
      border = JBUI.Borders.emptyTop(value)
      resetSizeCache()
    }

  var searchPattern: String = ""
    set(value) {
      field = value
      val offsets = findMatches(value)
      val selected = nearestMatchIndex(offsets)
      updateSearchMatches(SearchMatches(offsets, value.length, selected))
      scrollToMatch(selected)
    }

  var selectedSearchMatch: Int
    get() = searchMatches.selected
    set(value) {
      if (value == searchMatches.selected) return
      updateSearchMatches(searchMatches.copy(selected = value))
      scrollToMatch(value)
    }

  override fun setText(t: String?) {
    super.setText(t)
    resetSizeCache()
    updateSearchMatches(SearchMatches(findMatches(searchPattern), searchPattern.length, 0))
  }

  override fun setContentLayout(contentLayout: DocumentationContentLayout) {
    super.setContentLayout(contentLayout)
    resetSizeCache()
  }

  override fun setInPopup(inPopup: Boolean) {
    super.setInPopup(inPopup)
    resetSizeCache()
  }

  override fun doLayout() {
    super.doLayout()
    val bounds = findDefinitionToggleBounds()
    if (bounds == definitionToggleBounds) return
    val oldBounds = definitionToggleBounds
    definitionToggleBounds = bounds
    firePropertyChange(DEFINITION_TOGGLE_BOUNDS_PROPERTY, oldBounds, bounds)
  }

  override fun uiDataSnapshot(sink: DataSink) {
    sink[DOCUMENTATION_BROWSER] = browser
    sink[DocumentationHtmlUtil.SELECTED_QUICK_DOC_TEXT] = selectedText?.replace(160.toChar(), ' ') // IDEA-86633
    if (!isCustomSettingsEnabled) {
      sink[DOCUMENTATION_FONT_SIZE] = fontSizeModel
    }
  }

  override fun getPreferredWidth(): Int {
    if (packedWidth >= 0) return packedWidth
    val minWidth = contentLayout.popupMinWidth()
    val maxWidth = JBUIScale.scale(PopupLayoutConstraints.MAX_WIDTH)
    val width = getPackedWidth(minWidth, maxWidth)
    val unusedWidth = if (width < maxWidth) 0 else unusedWidthAfterWrap(width)
    return (width - unusedWidth).coerceAtLeast(minWidth).also { packedWidth = it }
  }

  private fun unusedWidthAfterWrap(width: Int): Int {
    getPackedHeight(width)
    val views = getUI().getRootView(this).descendants().toList()
    if (views.any { it.element?.name == HTML.Tag.TABLE.toString() }) return 0

    return views.filterIsInstance<FlowView>()
      .flatMap { flow -> (0 until flow.viewCount).map { flow.getFlowSpan(it) - flow.getView(it).getPreferredSpan(View.X_AXIS) } }
      .minOrNull()?.toInt()?.coerceAtLeast(0) ?: 0
  }

  override fun getPreferredHeight(width: Int): Int {
    val definiteWidth = if (width == Int.MAX_VALUE) preferredWidth else width
    return packedHeights.getOrPut(definiteWidth) { getPackedHeight(getPackedWidth(definiteWidth, definiteWidth)) }
  }

  private fun resetSizeCache() {
    packedWidth = -1
    packedHeights.clear()
  }

  private fun updateFont() {
    val custom = customFontSize
    if (custom != null) {
      font = UIUtil.getFontWithFallback(fontName, Font.PLAIN, JBUIScale.scale(custom).toInt())
    }
    else {
      documentationFontSize?.let(::applyFontProps)
    }
    resetSizeCache()
  }

  private fun findDefinitionToggleBounds(): Rectangle? {
    val link = DocumentationHtmlUtil.findLink(document, TOGGLE_EXPANDABLE_DEFINITION) ?: return null
    return modelToView2D(link.startOffset)?.bounds
  }

  private fun updateSearchMatches(matches: SearchMatches) {
    val oldMatches = searchMatches
    searchMatches = matches
    firePropertyChange(SEARCH_MATCHES_PROPERTY, oldMatches, matches)
  }

  private fun findMatches(pattern: String): List<Int> {
    if (pattern.isEmpty()) return emptyList()
    val text = document.getText(0, document.length)
    val result = ArrayList<Int>()
    var index = 0
    while (index < text.length) {
      index = StringUtil.indexOfIgnoreCase(text, pattern, index)
      if (index == -1) break
      result.add(index)
      index += pattern.length
    }
    return result
  }

  private fun nearestMatchIndex(offsets: List<Int>): Int {
    if (offsets.isEmpty()) return 0
    val center = Point(visibleRect.centerX.toInt(), visibleRect.centerY.toInt())
    val currentOffset = viewToModel2D(center)
    val nearest = offsets.minBy { abs(it - currentOffset) }
    return offsets.indexOf(nearest)
  }

  private fun scrollToMatch(index: Int) {
    val offset = searchMatches.offsets.getOrNull(index) ?: return
    val bounds = modelToView2D(offset)?.bounds ?: return
    scrollRectToVisible(bounds)
  }
}
