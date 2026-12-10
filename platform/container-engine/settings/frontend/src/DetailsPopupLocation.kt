// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import java.awt.Dimension
import java.awt.Point

/**
 * Returns the top-left corner of a popup of [popupSize] under the Details link, in the coordinates of the link.
 * The link is at the right end of the status line. The right edge of the popup is on the right edge of the link,
 * so the popup extends to the left and stays over the page.
 */
internal fun detailsPopupLocation(linkSize: Dimension, popupSize: Dimension): Point =
  Point(linkSize.width - popupSize.width, linkSize.height)
