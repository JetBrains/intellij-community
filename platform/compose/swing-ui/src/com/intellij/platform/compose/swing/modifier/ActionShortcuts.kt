// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.compose.swing.modifier

import com.intellij.openapi.actionSystem.AnAction
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.compose.swing.modifier.RestorePolicy
import org.jetbrains.compose.swing.modifier.SwingModifier
import javax.swing.JComponent

/**
 * Registers the shortcut set of each action in [actions] on the component while the component is attached.
 *
 * A shortcut works when the focus is in the component or in a component inside it.
 * The modifier unregisters the shortcuts when the component is detached, or when the list changes.
 * The modifier compares the lists by equality. Remember the actions, because an action created during composition
 * makes a new list on each recomposition, and the modifier then registers the shortcuts again.
 *
 * @param actions the actions whose shortcut sets the component handles
 * @see com.intellij.openapi.actionSystem.AnAction.registerCustomShortcutSet
 */
@ApiStatus.Experimental
public fun SwingModifier.actionShortcuts(actions: List<AnAction>): SwingModifier = this then ActionShortcutsElement(actions.toList())

private class ActionShortcutsElement(private val actions: List<AnAction>) : SwingModifier.NodeElement<JComponent, ActionShortcutsNode>() {
  override val name: String get() = "actionShortcuts"

  override val declaredValues: Map<String, Any?> get() = mapOf("actions" to actions)

  override val targetType: Class<JComponent> get() = JComponent::class.java

  override val restores: RestorePolicy get() = RestorePolicy.None

  override fun equals(other: Any?): Boolean = other is ActionShortcutsElement && actions == other.actions

  override fun hashCode(): Int = actions.hashCode()

  override fun create(): ActionShortcutsNode = ActionShortcutsNode()

  override fun update(node: ActionShortcutsNode) {
    node.actions = actions
  }
}

private class ActionShortcutsNode : SwingModifier.ComponentNode<JComponent>() {
  var actions: List<AnAction> = emptyList()
    set(value) {
      if (field == value) return
      unregister()
      field = value
      register()
    }

  override fun onAttach() {
    register()
  }

  override fun onDetach() {
    unregister()
  }

  private fun register() {
    if (!isAttached) return
    for (action in actions) {
      action.registerCustomShortcutSet(component, null)
    }
  }

  private fun unregister() {
    if (!isAttached) return
    for (action in actions) {
      action.unregisterCustomShortcutSet(component)
    }
  }
}
