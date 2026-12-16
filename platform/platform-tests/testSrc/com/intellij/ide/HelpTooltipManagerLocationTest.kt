// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide

import com.intellij.ui.ClientProperty
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.Dimension
import java.awt.Point
import java.util.function.Supplier
import javax.swing.JPanel

/** The place of a plain tooltip: the component gives it with [HelpTooltipManager.LOCATION_PROPERTY]. */
internal class HelpTooltipManagerLocationTest {
  private val popupSize = Dimension(200, 40)
  private val mouseLocation = Point(70, 10)

  @Test
  fun `a component gives the place of its tooltip`() {
    val owner = JPanel().apply { setSize(100, 30) }
    ClientProperty.put(owner, HelpTooltipManager.LOCATION_PROPERTY, Supplier { Point(4, 30) })

    assertThat(HelpTooltipManager().getPopupLocation(owner, popupSize, mouseLocation)).isEqualTo(Point(4, 30))
  }

  @Test
  fun `a component with no place gets the tooltip at the mouse pointer`() {
    val owner = JPanel().apply { setSize(100, 30) }
    val atMousePointer = HelpTooltip.Alignment.CURSOR.getPointFor(owner, popupSize, mouseLocation)

    assertThat(HelpTooltipManager().getPopupLocation(owner, popupSize, mouseLocation)).isEqualTo(atMousePointer)

    ClientProperty.put(owner, HelpTooltipManager.LOCATION_PROPERTY, Supplier { null })
    assertThat(HelpTooltipManager().getPopupLocation(owner, popupSize, mouseLocation)).isEqualTo(atMousePointer)
  }
}
