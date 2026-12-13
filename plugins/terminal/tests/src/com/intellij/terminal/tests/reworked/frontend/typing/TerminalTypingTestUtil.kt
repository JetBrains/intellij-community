package com.intellij.terminal.tests.reworked.frontend.typing

import java.awt.event.InputEvent

/**
 * Each modifier that makes a Backspace press a modified Backspace. The typing tracker does not predict a modified Backspace,
 * so each one ends the typing.
 */
internal val MODIFIED_BACKSPACE_MASKS: List<Int> = listOf(
  InputEvent.ALT_DOWN_MASK,
  InputEvent.ALT_GRAPH_DOWN_MASK,
  InputEvent.CTRL_DOWN_MASK,
  InputEvent.META_DOWN_MASK,
  InputEvent.SHIFT_DOWN_MASK,
)
