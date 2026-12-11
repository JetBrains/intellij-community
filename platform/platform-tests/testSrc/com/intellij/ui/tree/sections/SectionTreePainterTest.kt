// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.tree.sections

import com.intellij.ui.tree.ui.DefaultControl
import com.intellij.util.ui.JBUI
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

internal class SectionTreePainterTest {
  private val chevron = DefaultControl()
  private val inset = JBUI.scale(8)

  /** One indent level: one icon slot and the icon-label gap. */
  private val step = JBUI.scale(16) + JBUI.scale(4)

  @Test
  fun `in the classic look the chevron of a child row stands below the parent icon and its icon below the parent label`() {
    val painter = SectionTreePainter(classic = { true })

    assertThat(painter.getControlOffset(chevron, 1, false)).isEqualTo(inset)
    val parentIcon = painter.getRendererOffset(chevron, 1, false)
    assertThat(parentIcon).isEqualTo(inset + step)
    val parentLabel = parentIcon + step

    assertThat(painter.getControlOffset(chevron, 2, false)).isEqualTo(parentIcon)
    assertThat(painter.getRendererOffset(chevron, 2, false)).isEqualTo(parentLabel)
    // A leaf keeps the empty chevron slot, so its icon stays in the column of the icon of an expandable row.
    assertThat(painter.getControlOffset(chevron, 2, true)).isEqualTo(-1)
    assertThat(painter.getRendererOffset(chevron, 2, true)).isEqualTo(parentLabel)
  }

  @Test
  fun `in the sections look a top-level row has no chevron slot and its child rows lose one indent level`() {
    val painter = SectionTreePainter(classic = { false }, topLevelChevronOnHover = { true })

    assertThat(painter.getControlOffset(chevron, 1, false)).isEqualTo(-1)
    assertThat(painter.getRendererOffset(chevron, 1, false)).isEqualTo(inset)

    // The chevron of a child row stands below the icon of the section header.
    assertThat(painter.getControlOffset(chevron, 2, false)).isEqualTo(inset)
    assertThat(painter.getRendererOffset(chevron, 2, false)).isEqualTo(inset + step)
    assertThat(painter.getControlOffset(chevron, 3, false)).isEqualTo(inset + step)
    assertThat(painter.getRendererOffset(chevron, 3, true)).isEqualTo(inset + 2 * step)
  }

  @Test
  fun `the sections look keeps the child indent of a header row while the collapse is off`() {
    var collapse = true
    val painter = SectionTreePainter(classic = { false }, collapseTopLevelChildIndent = { collapse })
    assertThat(painter.getRendererOffset(chevron, 2, true)).isEqualTo(painter.getRendererOffset(chevron, 1, true))

    collapse = false
    assertThat(painter.getRendererOffset(chevron, 2, true)).isEqualTo(painter.getRendererOffset(chevron, 1, true) + step)
  }

  @Test
  fun `the classic look ignores the collapse of the header child indent`() {
    val painter = SectionTreePainter(classic = { true }, collapseTopLevelChildIndent = { true })
    assertThat(painter.getRendererOffset(chevron, 2, true)).isEqualTo(painter.getRendererOffset(chevron, 1, true) + step)
  }

  @Test
  fun `a flat list starts its icons at the row inset`() {
    val painter = SectionTreePainter(classic = { true }, topLevelRowsReserveChevronSlot = { false })
    assertThat(painter.getControlOffset(chevron, 1, true)).isEqualTo(-1)
    assertThat(painter.getRendererOffset(chevron, 1, true)).isEqualTo(inset)
  }

  @Test
  fun `a row control gives the indent level in place of the depth`() {
    val painter = SectionTreePainter(classic = { false }, collapseTopLevelChildIndent = { false })
    val control = SectionTreeRowControl(chevron, indentLevel = 0, topInset = 0)

    assertThat(painter.getControlOffset(control, 3, false)).isEqualTo(inset)
    assertThat(painter.getRendererOffset(control, 3, false)).isEqualTo(inset + step)
    assertThat(control.width).isEqualTo(chevron.width)
  }
}
