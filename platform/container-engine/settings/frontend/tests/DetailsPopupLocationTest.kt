// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.awt.Dimension
import java.awt.Point

class DetailsPopupLocationTest {
  @Test
  fun `the popup is under the link and its right edge is on the right edge of the link`() {
    val link = Dimension(42, 18)
    val popup = Dimension(420, 120)
    val location = detailsPopupLocation(link, popup)
    assertEquals(Point(42 - 420, 18), location)
    assertEquals(link.width, location.x + popup.width)
  }
}
