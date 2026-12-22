package com.intellij.ui.layout

import net.miginfocom.layout.PlatformDefaults
import net.miginfocom.swing.MigLayout
import org.junit.jupiter.api.Test
import java.awt.Insets
import java.awt.Rectangle
import javax.swing.JPanel
import javax.swing.border.EmptyBorder
import kotlin.test.assertEquals

/**
 * Checks that the parent border does not cut a component that has a visual padding.
 * See [MigLayout issue 123](https://github.com/mikaelgrev/miglayout/issues/123).
 */
class MigLayoutVisualPaddingTest {
  @Test
  fun `component with zero visual padding fills the area inside the parent border`() {
    assertEquals(Rectangle(12, 12, 176, 76), layoutInParentWithBorder(visualPadding = Insets(0, 0, 0, 0)))
  }

  @Test
  fun `visual padding extends the component into the parent border`() {
    assertEquals(Rectangle(8, 8, 184, 84), layoutInParentWithBorder(visualPadding = Insets(4, 4, 4, 4)))
  }

  private fun layoutInParentWithBorder(visualPadding: Insets): Rectangle {
    val component = JPanel()
    component.putClientProperty(PlatformDefaults.VISUAL_PADDING_PROPERTY, visualPadding)

    val parent = JPanel(MigLayout("fill, insets 0"))
    parent.border = EmptyBorder(12, 12, 12, 12)
    parent.add(component, "grow")
    parent.setSize(200, 100)
    parent.doLayout()
    return component.bounds
  }
}
