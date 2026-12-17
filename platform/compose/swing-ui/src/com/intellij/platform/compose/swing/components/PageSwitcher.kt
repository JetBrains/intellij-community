// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.compose.swing.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.intellij.icons.AllIcons
import com.intellij.ide.IdeBundle
import com.intellij.util.ui.GraphicsUtil
import com.intellij.util.ui.JBUI
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.style.horizontalAlignment
import org.jetbrains.compose.swing.foundation.graphics.RoundedCornerShape
import org.jetbrains.compose.swing.foundation.graphics.background
import org.jetbrains.compose.swing.foundation.layout.Alignment
import org.jetbrains.compose.swing.foundation.layout.Box
import org.jetbrains.compose.swing.foundation.layout.Row
import org.jetbrains.compose.swing.foundation.layout.padding
import org.jetbrains.compose.swing.foundation.layout.width
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.style.font
import org.jetbrains.compose.swing.tooling.Preview
import javax.swing.SwingConstants

/**
 * A row of controls that switches between pages and shows the current page number.
 *
 * The switcher shows a previous button, a centered `page/total` label, and a next button.
 * Both buttons wrap around the first and last pages.
 * The label keeps the width of the widest page number, so the buttons do not shift when the page changes.
 *
 * The button clicks do not close an open editor hint.
 *
 * @param pageIndex the zero-based index of the current page
 * @param pageCount the total number of pages; must be positive
 * @param onPageChange called with the next zero-based page index when the user clicks a button
 * @param modifier the [SwingModifier] for the switcher
 */
@Composable
@ApiStatus.Internal
public fun PageSwitcher(
  pageIndex: Int,
  pageCount: Int,
  onPageChange: (Int) -> Unit,
  modifier: SwingModifier = SwingModifier,
) {
  require(pageCount > 0) { "pageCount must be positive: $pageCount" }

  val currentIndex = pageIndex.coerceIn(0, pageCount - 1)
  val font = JBUI.Fonts.label(12f)
  val labelWidth = remember(pageCount, font) {
    val metrics = GraphicsUtil.fontMetrics(font)
    (1..pageCount).maxOf { metrics.stringWidth("$it/$pageCount") }
  }

  Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    IconButton(
      icon = AllIcons.General.ArrowLeft,
      tooltip = IdeBundle.message("button.previous"),
      onClick = { onPageChange((currentIndex + pageCount - 1) % pageCount) },
      keepsHintOpen = true,
      hoverInset = BUTTON_HOVER_INSET,
      iconInset = BUTTON_ICON_INSET,
    )

    Label(
      "${currentIndex + 1}/$pageCount",
      modifier = SwingModifier.width(labelWidth + 2 * JBUI.scale(LABEL_HORIZONTAL_PADDING)),
      style = {
        font(font)
        horizontalAlignment(SwingConstants.CENTER)
      },
    )

    IconButton(
      icon = AllIcons.General.ArrowRight,
      tooltip = IdeBundle.message("button.next"),
      onClick = { onPageChange((currentIndex + 1) % pageCount) },
      keepsHintOpen = true,
      hoverInset = BUTTON_HOVER_INSET,
      iconInset = BUTTON_ICON_INSET,
    )
  }
}

private const val LABEL_HORIZONTAL_PADDING: Int = 4
private const val BUTTON_HOVER_INSET: Int = 2
private const val BUTTON_ICON_INSET: Int = 5

@Preview
@Composable
@Suppress("unused")
private fun PageSwitcherPreview() {
  var pageIndex by remember { mutableIntStateOf(0) }

  Box(contentAlignment = Alignment.Center) {
    PageSwitcher(
      pageIndex = pageIndex,
      pageCount = 4,
      onPageChange = { pageIndex = it },
      modifier = SwingModifier
        .background(JBUI.CurrentTheme.Popup.BACKGROUND, RoundedCornerShape(JBUI.scale(8).toFloat()))
        .padding(start = JBUI.scale(5), top = JBUI.scale(8), end = JBUI.scale(7), bottom = JBUI.scale(8)),
    )
  }
}
