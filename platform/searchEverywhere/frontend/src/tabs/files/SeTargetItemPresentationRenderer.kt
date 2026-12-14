// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.searchEverywhere.frontend.tabs.files

import com.intellij.ide.actions.SETextShortener
import com.intellij.ide.rpc.util.textRange
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.searchEverywhere.SeItemDataKeys
import com.intellij.platform.searchEverywhere.frontend.ui.SeResultListItemRow
import com.intellij.platform.searchEverywhere.frontend.ui.SeResultListRow
import com.intellij.platform.searchEverywhere.frontend.ui.asPropertyBeans
import com.intellij.platform.searchEverywhere.frontend.ui.weightTextIfEnabled
import com.intellij.platform.searchEverywhere.presentations.SeTargetItemPresentationImpl
import com.intellij.ui.JBColor
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.dsl.listCellRenderer.LcrInitParams
import com.intellij.ui.dsl.listCellRenderer.listCellRenderer
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import com.intellij.util.ui.UIUtil
import org.jetbrains.annotations.ApiStatus.Internal
import javax.swing.JList
import javax.swing.ListCellRenderer

@Internal
class SeTargetItemPresentationRenderer(private val resultList: JList<SeResultListRow>) {
  fun get(): ListCellRenderer<SeResultListRow> = listCellRenderer {
    val presentation = (value as SeResultListItemRow).item.presentation as SeTargetItemPresentationImpl
    uiInspectorContext = presentation.uiInspectorInfo.asPropertyBeans()

    val selected = selected
    selectionColor = UIUtil.getListBackground(selected, selected)
    presentation.backgroundColor?.let { background = it }

    // Only the semantic search plugin declares the registry key, so the renderer reads it for a semantic item only
    val isSemantic = (value as SeResultListItemRow).item.additionalInfo[SeItemDataKeys.IS_SEMANTIC].toBoolean()
    if (isSemantic && Registry.`is`("search.everywhere.ml.semantic.highlight.items", false)) {
      background = JBColor.GREEN.darker().darker()
    }

    presentation.icon?.let { icon(it) }

    // Calculate widths
    val defaultGapWidth = JBUI.scale(6)
    val bordersWidth = 2 * JBUI.CurrentTheme.Popup.Selection.LEFT_RIGHT_INSET.get() +
                       JBUI.CurrentTheme.Popup.Selection.innerInsets().left + JBUI.CurrentTheme.Popup.Selection.innerInsets().right
    val iconsWidth = (presentation.icon?.iconWidth ?: 0) + (presentation.locationIcon?.iconWidth ?: 0)

    val fontMetrics = resultList.getFontMetrics(resultList.font)

    // Calculate the combined width without locationText.
    // If it is larger than the available space, we need to hide the locationIcon to avoid text overlap (IJPL-188565).
    var nonLocationContentWidth = 2 * defaultGapWidth + bordersWidth + iconsWidth

    var presentableTextWidth = fontMetrics.stringWidth(presentation.presentableText)
    val locationTextWidth = presentation.locationText?.let { fontMetrics.stringWidth(it) } ?: 0
    val locationTextWidthWithGap = if (locationTextWidth > 0) locationTextWidth + defaultGapWidth else 0
    val width = resultList.width

    val maxPresentableTextWidth = width - nonLocationContentWidth - locationTextWidthWithGap.coerceAtMost(width / 3)
    val presentableText = if (presentation.shouldKeepLocationVisible && presentableTextWidth > maxPresentableTextWidth) {
      val newText = SETextShortener.getShortenText(presentation.presentableText, maxPresentableTextWidth) { fontMetrics.stringWidth(it) }
      presentableTextWidth = fontMetrics.stringWidth(newText)
      newText
    }
    else presentation.presentableText

    nonLocationContentWidth += presentableTextWidth

    text(presentableText) {
      accessibleName = presentation.presentableText + (presentation.containerText?.let { " $it" } ?: "")

      if (presentation.presentableTextStrikethrough) {
        attributes = SimpleTextAttributes(SimpleTextAttributes.STYLE_STRIKEOUT, presentation.presentableTextFgColor)
      }
      else if (presentation.presentableTextErrorHighlight) {
        attributes = SimpleTextAttributes(SimpleTextAttributes.STYLE_WAVED,
                                          presentation.presentableTextFgColor,
                                          JBColor.RED)
      }
      else {
        presentation.presentableTextFgColor?.let { foreground = it }
      }

      if (selected) {
        speedSearch {
          val textRange = TextRange(0, presentableText.length)
          ranges = presentation.presentableTextMatchedRanges?.map { it.textRange() }?.filter { textRange.contains(it) }
        }
      }
    }

    weightTextIfEnabled(value)

    presentation.containerText?.let { containerText ->
      val keepLocationVisibleSpace = if (presentation.shouldKeepLocationVisible) JBUI.scale(54) else 0
      val maxContainerTextWidth = width - presentableTextWidth - JBUI.scale(16) - locationTextWidth - JBUI.scale(20) - keepLocationVisibleSpace

      // If shouldKeepLocationVisible is true, then it doesn't make sense to show container text
      // if there's not enough space even for 2 letters with ellipsis
      if (presentation.shouldKeepLocationVisible && maxContainerTextWidth <= JBUI.scale(25)) return@let

      val shortenContainerText = SETextShortener.getShortenContainerText(
        containerText,
        maxContainerTextWidth
      ) { fontMetrics.stringWidth(it) }

      nonLocationContentWidth += fontMetrics.stringWidth(shortenContainerText)

      text(shortenContainerText) {
        accessibleName = null
        attributes = SimpleTextAttributes.GRAYED_ATTRIBUTES

        if (selected) {
          val prefixBoundary = shortenContainerText.commonPrefixWith(containerText).length - 1
          val suffixBoundary = containerText.length - shortenContainerText.commonSuffixWith(containerText).length + 1
          val postSuffixShiftAmount = containerText.length - shortenContainerText.length

          speedSearch {
            ranges = presentation.containerTextMatchedRanges?.map { it.textRange() }?.filter { range ->
              range.endOffset <= prefixBoundary || range.startOffset >= suffixBoundary
            }?.map { range ->
              if (range.startOffset >= suffixBoundary) {
                range.shiftLeft(postSuffixShiftAmount)
              }
              else {
                range
              }
            }
          }
        }
      }
    }

    presentation.locationText?.let { locationText ->
      @Suppress("HardCodedStringLiteral")
      text(locationText) {
        accessibleName = null
        align = LcrInitParams.Align.RIGHT
        foreground =
          if (selected) NamedColorUtil.getListSelectionForeground(true)
          else NamedColorUtil.getInactiveTextColor()
      }

      if (nonLocationContentWidth < resultList.width) {
        presentation.locationIcon?.let { locationIcon ->
          icon(locationIcon)
        }
      }
    }
  }
}