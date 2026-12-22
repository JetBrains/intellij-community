// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diff.impl.ui

import com.intellij.ui.SeparatorComponent
import com.intellij.ui.SeparatorOrientation
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.AlignY
import com.intellij.ui.dsl.builder.EmptySpacingConfiguration
import com.intellij.ui.dsl.builder.RowLayout
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.plus
import com.intellij.ui.dsl.gridLayout.UnscaledGaps
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.JBUI.Borders
import org.jetbrains.annotations.ApiStatus
import java.awt.Dimension
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Just a utility because calling UI DSL from Java is too inconvenient
 */
@ApiStatus.Internal
object DiffHeaderToolbarUtil {
  private val DEFAULT_GAP = UnscaledGaps(left = 10)

  /**
   * Lays out a header with the [statusComponent] before the [rightComponents].
   * The [statusComponent] fills the height of the header, so its text centers like the text of a toolbar button.
   */
  @JvmStatic
  fun createLayoutPanel(
    leftComponent: JComponent,
    statusComponent: JComponent,
    vararg rightComponents: JComponent,
  ): JPanel {
    return createLayoutPanel(leftComponent, statusComponent, rightComponents.map { it to DEFAULT_GAP })
  }

  /**
   * Lays out the header of the diff, as [createLayoutPanel] does.
   * The toolbars, the [separator] and the [diffToolChooser] have smaller gaps before them than the other components.
   */
  @JvmStatic
  fun createDiffLayoutPanel(
    leftComponent: JComponent,
    statusComponent: JComponent,
    progressBar: JComponent,
    separator: JComponent,
    rightToolbarBeforeDiffToolChooser: JComponent,
    diffToolChooser: JComponent,
    rightToolbar: JComponent,
  ): JPanel {
    return createLayoutPanel(leftComponent, statusComponent, listOf(
      progressBar to DEFAULT_GAP,
      separator to UnscaledGaps(left = 4),
      rightToolbarBeforeDiffToolChooser to UnscaledGaps(left = 4),
      diffToolChooser to UnscaledGaps(left = 8),
      rightToolbar to UnscaledGaps(left = 4),
    ))
  }

  /**
   * Creates a vertical line that looks like a toolbar separator, for a place between two header components.
   */
  @JvmStatic
  fun createSeparator(): JComponent {
    return object : SeparatorComponent(JBUI.CurrentTheme.Toolbar.SEPARATOR_COLOR, SeparatorOrientation.VERTICAL) {
      override fun getPreferredSize(): Dimension = JBUI.size(1, 20)
    }
  }

  private fun createLayoutPanel(
    leftComponent: JComponent,
    statusComponent: JComponent,
    rightComponents: List<Pair<JComponent, UnscaledGaps>>,
  ): JPanel {
    return panel {
      customizeSpacingConfiguration(EmptySpacingConfiguration()) {
        row {
          cell(leftComponent).align(AlignX.LEFT + AlignY.CENTER).resizableColumn()
          cell(statusComponent).align(AlignX.RIGHT + AlignY.FILL).customize(DEFAULT_GAP)
          rightComponents.forEach { (component, gaps) ->
            cell(component).align(AlignX.RIGHT + AlignY.CENTER).customize(gaps)
          }
        }.layout(RowLayout.INDEPENDENT).resizableRow()
      }
    }.andTransparent().withBorder(Borders.empty(0, 1))
  }
}
