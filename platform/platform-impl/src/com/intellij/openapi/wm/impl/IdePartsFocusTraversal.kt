// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl

import com.intellij.util.ui.table.ComponentsListFocusTraversalPolicy
import java.awt.AWTKeyStroke
import java.awt.Component
import java.awt.Container
import java.awt.FocusTraversalPolicy
import java.awt.KeyboardFocusManager
import java.awt.event.KeyEvent

internal fun installArrowKeysFocusTraversal(container: Container, policy: FocusTraversalPolicy) {
  container.isFocusCycleRoot = true
  container.isFocusTraversalPolicyProvider = true
  container.focusTraversalPolicy = policy
  val kfm = KeyboardFocusManager.getCurrentKeyboardFocusManager()
  container.setFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS,
                                  kfm.getDefaultFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS) +
                                  AWTKeyStroke.getAWTKeyStroke(KeyEvent.VK_RIGHT, 0))
  container.setFocusTraversalKeys(KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS,
                                  kfm.getDefaultFocusTraversalKeys(KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS) +
                                  AWTKeyStroke.getAWTKeyStroke(KeyEvent.VK_LEFT, 0))
}

internal fun installItemsFocusTraversal(container: Container, items: () -> List<Component>, wrapTarget: () -> Component? = { null }) {
  installArrowKeysFocusTraversal(container, ItemsFocusTraversalPolicy(items, wrapTarget))
}

private class ItemsFocusTraversalPolicy(
  private val items: () -> List<Component>,
  private val wrapTarget: () -> Component?,
) : ComponentsListFocusTraversalPolicy(true) {
  override fun getOrderedComponents(): List<Component> = items()

  override fun getComponentAfter(aContainer: Container, aComponent: Component): Component? =
    super.getComponentAfter(aContainer, aComponent) ?: wrapTarget() ?: getFirstComponent(aContainer)

  override fun getComponentBefore(aContainer: Container, aComponent: Component): Component? =
    super.getComponentBefore(aContainer, aComponent) ?: wrapTarget() ?: getLastComponent(aContainer)

  override fun getDefaultComponent(aContainer: Container): Component? = null
}
