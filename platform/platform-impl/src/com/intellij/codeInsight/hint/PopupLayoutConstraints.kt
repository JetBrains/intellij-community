// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hint

import org.jetbrains.annotations.ApiStatus

/**
 * Holds the layout values of the inspection popup, the documentation popup, and their toolbars.
 *
 * All sizes are in unscaled pixels. Scale them with [com.intellij.util.ui.JBUI.scale] before use.
 * Some values derive from other values. A change in one value moves all controls that depend on it.
 */
@ApiStatus.Internal
object PopupLayoutConstraints {
  /**
   * The minimum width of a popup.
   */
  const val MIN_WIDTH: Int = 300

  /**
   * The minimum width of an inspection popup that shows the inspection description.
   */
  const val MIN_WIDTH_WITH_DESCRIPTION: Int = 500

  /**
   * The maximum width of a popup.
   * The documentation popup and the inspection popup use the same limit, so a combined popup has one width.
   */
  const val MAX_WIDTH: Int = 650

  /**
   * The maximum height of a documentation popup.
   * Longer documentation scrolls.
   */
  const val DOCUMENTATION_MAX_HEIGHT: Int = 500

  /**
   * The minimum height of the scrollable area in a documentation popup.
   * Shorter documentation keeps its preferred height.
   */
  const val DOCUMENTATION_MIN_HEIGHT: Int = 100

  /**
   * The minimum height of the scrollable message area in an inspection tooltip.
   * Shorter messages keep their preferred height.
   */
  const val TOOLTIP_MIN_HEIGHT: Int = 48

  /**
   * The minimum width of a documentation popup that shows only code.
   */
  const val CODE_ONLY_MIN_WIDTH: Int = 200

  /**
   * A text with this number of characters or fewer gets the minimum width.
   */
  const val SHORT_TEXT_LENGTH: Int = 200

  /**
   * A text with this number of characters or more gets the maximum width.
   * Between [SHORT_TEXT_LENGTH] and this length, the width increases in proportion to the length.
   */
  const val LONG_TEXT_LENGTH: Int = 1000

  /**
   * The horizontal padding of the popup content.
   * The severity icon, the text, and the action row start at this offset.
   */
  const val POPUP_PADDING: Int = 12

  /**
   * The top padding of the page switcher and of a page in a paged inspection popup.
   */
  const val COMPACT_PADDING: Int = 8

  /**
   * The padding of the content in the documentation popup.
   */
  const val DOCUMENTATION_PADDING: Int = 8

  /**
   * The gap above the expanded tooltip description and above the action row.
   */
  const val SECTION_GAP: Int = 16

  /**
   * The gap above a paragraph in the expanded tooltip description.
   */
  const val PARAGRAPH_GAP: Int = 8

  /**
   * The gap between an icon and its text, between an action and its shortcut, and between the location label and the toolbar.
   */
  const val ITEM_GAP: Int = 6

  /**
   * The gap between two groups of actions in the action row.
   */
  const val GROUP_GAP: Int = 20

  /**
   * The font size of the expanded tooltip description before scaling.
   */
  const val FONT_SIZE: Float = 12f

  /**
   * The line height of the text in the expanded tooltip description and of the definition toggle.
   */
  const val LINE_HEIGHT: Int = 16

  /**
   * The line height of a paragraph in the documentation popup.
   */
  const val DOCUMENTATION_LINE_HEIGHT: Int = 18

  /**
   * The size of an icon in a popup toolbar.
   */
  const val ICON_SIZE: Int = 16

  /**
   * The size of a button in a popup toolbar.
   */
  const val TOOLBAR_BUTTON_SIZE: Int = 26

  /**
   * The size of the hover background of a button in a popup toolbar.
   */
  const val TOOLBAR_BUTTON_HOVER_SIZE: Int = 22

  /**
   * The space between the edge of a toolbar button and its hover background.
   * A toolbar button gets this space as its border, because the button paints the hover background inside its insets.
   */
  const val TOOLBAR_BUTTON_HOVER_INSET: Int = (TOOLBAR_BUTTON_SIZE - TOOLBAR_BUTTON_HOVER_SIZE) / 2

  /**
   * The space between the edge of a toolbar button and its icon.
   */
  const val TOOLBAR_BUTTON_ICON_INSET: Int = (TOOLBAR_BUTTON_SIZE - ICON_SIZE) / 2

  /**
   * The space between the popup edge and a toolbar button.
   * With this space, the button icon aligns with the content edge.
   * The description toggle and the page switcher use it, so their buttons align with each other.
   */
  const val TOOLBAR_EDGE_INSET: Int = POPUP_PADDING - TOOLBAR_BUTTON_ICON_INSET

  /**
   * The space between the popup edge and the toolbar in the corner of the documentation popup.
   */
  const val TOOLBAR_MARGIN: Int = 8

  /**
   * The corner radius of the background behind the toolbar in the corner of the documentation popup.
   */
  const val TOOLBAR_ARC: Int = 8

  /**
   * The horizontal padding of the page number label in a switcher.
   */
  const val SWITCHER_LABEL_PADDING: Int = 4

  /**
   * The space between the popup edge and the first button of the page switcher.
   */
  const val PAGE_SWITCHER_START_INSET: Int = 5

  /**
   * The horizontal space between the edge of the documentation popup and its page switcher.
   */
  const val DOCUMENTATION_SWITCHER_INSET: Int = DOCUMENTATION_PADDING - 4

  /**
   * The space that the problem text keeps free for the description toggle.
   * It is the overlap of the toggle with the content, plus one pixel.
   */
  const val DESCRIPTION_TOGGLE_CLEARANCE: Int = TOOLBAR_EDGE_INSET + TOOLBAR_BUTTON_SIZE - POPUP_PADDING + 1

  /**
   * The vertical padding of the row with the definition toggle in the documentation popup.
   */
  const val DEFINITION_TOGGLE_PADDING: Int = 6
}
