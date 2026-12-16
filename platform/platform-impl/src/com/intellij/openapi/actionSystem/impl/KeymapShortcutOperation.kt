// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet")

package com.intellij.openapi.actionSystem.impl

import com.intellij.diagnostic.PluginException
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.KeyboardGestureAction
import com.intellij.openapi.actionSystem.KeyboardModifierGestureShortcut
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.actionSystem.Shortcut
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.keymap.KeymapUtil.getKeyStroke
import com.intellij.ui.KeyStrokeAdapter
import com.intellij.util.xml.dom.XmlElement
import javax.swing.KeyStroke

private const val KEYMAP_ATTR_NAME = "keymap"

internal sealed interface KeymapShortcutOperation

internal data class AddShortcutOperation(@JvmField val actionId: String, @JvmField val shortcut: Shortcut) : KeymapShortcutOperation

internal data class RemoveAllShortcutsOperation(@JvmField val actionId: String) : KeymapShortcutOperation

internal data class RemoveShortcutOperation(@JvmField val actionId: String, @JvmField val shortcut: Shortcut) : KeymapShortcutOperation

internal data class TakeShortcutOperation(
  @JvmField val actionId: String,
  @JvmField val previousActionId: String,
  @JvmField val shortcut: Shortcut,
) : KeymapShortcutOperation

/**
 * The action whose own shortcuts the operation changes, or null for [TakeShortcutOperation], which changes another action.
 */
internal val KeymapShortcutOperation.baseActionId: String?
  get() = when (this) {
    is AddShortcutOperation -> actionId
    is RemoveShortcutOperation -> actionId
    is RemoveAllShortcutsOperation -> actionId
    is TakeShortcutOperation -> null
  }

internal fun processMouseShortcutNode(
  element: XmlElement,
  actionId: String,
  module: IdeaPluginDescriptor,
  keymapToOperations: MutableMap<String, MutableList<KeymapShortcutOperation>>,
  reportErrors: Boolean = true,
) {
  val keystrokeString = element.attributes.get("keystroke")
  if (keystrokeString.isNullOrBlank()) {
    reportActionError(module = module,
                      message = "\"keystroke\" attribute must be specified for action with id=$actionId",
                      reportErrors = reportErrors)
    return
  }

  val shortcut = try {
    KeymapUtil.parseMouseShortcut(keystrokeString)
  }
  catch (_: Exception) {
    reportActionError(module = module,
                      message = "\"keystroke\" attribute has invalid value for action with id=$actionId",
                      reportErrors = reportErrors)
    return
  }

  val keymapName = element.attributes.get(KEYMAP_ATTR_NAME)
  if (keymapName.isNullOrEmpty()) {
    reportActionError(module = module, message = "attribute \"keymap\" should be defined", reportErrors = reportErrors)
    return
  }

  processRemoveAndReplace(element = element,
                          actionId = actionId,
                          keymap = keymapName,
                          shortcut = shortcut,
                          keymapToOperations = keymapToOperations)
}

internal fun processKeyboardShortcutNode(
  element: XmlElement,
  actionId: String,
  module: PluginDescriptor,
  keymapToOperations: MutableMap<String, MutableList<KeymapShortcutOperation>>,
  reportErrors: Boolean = true,
) {
  val firstStrokeString = element.attributes.get("first-keystroke")
  if (firstStrokeString == null) {
    reportActionError(module = module,
                      message = "\"first-keystroke\" attribute must be specified for action with id=$actionId",
                      reportErrors = reportErrors)
    return
  }

  val firstKeyStroke = getKeyStroke(firstStrokeString)
  if (firstKeyStroke == null) {
    reportActionError(module = module,
                      message = "\"first-keystroke\" attribute has invalid value for action with id=$actionId",
                      reportErrors = reportErrors)
    return
  }

  var secondKeyStroke: KeyStroke? = null
  val secondStrokeString = element.attributes.get("second-keystroke")
  if (secondStrokeString != null) {
    secondKeyStroke = getKeyStroke(secondStrokeString)
    if (secondKeyStroke == null) {
      reportActionError(module = module,
                        message = "\"second-keystroke\" attribute has invalid value for action with id=$actionId",
                        reportErrors = reportErrors)
      return
    }
  }

  val keymapName = element.attributes.get(KEYMAP_ATTR_NAME)
  if (keymapName.isNullOrBlank()) {
    reportActionError(module = module, message = "attribute \"keymap\" should be defined", reportErrors = reportErrors)
    return
  }

  processRemoveAndReplace(element = element,
                          actionId = actionId,
                          keymap = keymapName,
                          shortcut = KeyboardShortcut(firstKeyStroke, secondKeyStroke),
                          keymapToOperations = keymapToOperations)
}

internal fun processKeyboardGestureShortcutNode(
  element: XmlElement,
  actionId: String,
  module: PluginDescriptor,
  keymapToOperations: MutableMap<String, MutableList<KeymapShortcutOperation>>,
  reportErrors: Boolean = true,
) {
  val strokeString = element.attributes.get("keystroke")
  if (strokeString == null) {
    reportActionError(module = module,
                      message = "\"keystroke\" attribute must be specified for action with id=$actionId",
                      reportErrors = reportErrors)
    return
  }

  // Modifier-key gestures use keymap XML spelling like "ctrl control", which KeymapUtil.getKeyStroke() cannot parse.
  val keyStroke = KeyStrokeAdapter.getKeyStroke(strokeString)
  if (keyStroke == null) {
    reportActionError(module = module,
                      message = "\"keystroke\" attribute has invalid value for action with id=$actionId",
                      reportErrors = reportErrors)
    return
  }

  val modifierString = element.attributes.get("modifier")
  val modifier = when {
    KeyboardGestureAction.ModifierType.dblClick.toString()
      .equals(modifierString, ignoreCase = true) -> KeyboardGestureAction.ModifierType.dblClick
    KeyboardGestureAction.ModifierType.hold.toString().equals(modifierString, ignoreCase = true) -> KeyboardGestureAction.ModifierType.hold
    else -> {
      reportActionError(module = module,
                        message = "\"modifier\" attribute has invalid value for action with id=$actionId",
                        reportErrors = reportErrors)
      return
    }
  }

  val keymapName = element.attributes.get(KEYMAP_ATTR_NAME)
  if (keymapName.isNullOrBlank()) {
    reportActionError(module = module, message = "attribute \"keymap\" should be defined", reportErrors = reportErrors)
    return
  }

  processRemoveAndReplace(element = element,
                          actionId = actionId,
                          keymap = keymapName,
                          shortcut = KeyboardModifierGestureShortcut.newInstance(modifier, keyStroke),
                          keymapToOperations = keymapToOperations)
}

private fun processRemoveAndReplace(
  element: XmlElement,
  actionId: String,
  keymap: String,
  shortcut: Shortcut,
  keymapToOperations: MutableMap<String, MutableList<KeymapShortcutOperation>>,
) {
  val operations = keymapToOperations.computeIfAbsent(keymap) { ArrayList() }
  val remove = element.attributes.get("remove").toBoolean()
  if (remove) {
    operations.add(RemoveShortcutOperation(actionId, shortcut))
  }

  val replace = element.attributes.get("replace-all").toBoolean()
  if (replace) {
    operations.add(RemoveAllShortcutsOperation(actionId))
  }
  if (!remove) {
    operations.add(AddShortcutOperation(actionId, shortcut))
    val takeFrom = element.attributes.get("take-from")
    if (!takeFrom.isNullOrBlank() && takeFrom != actionId) {
      operations.add(TakeShortcutOperation(actionId = actionId, previousActionId = takeFrom, shortcut = shortcut))
    }
  }
}

private fun reportActionError(module: PluginDescriptor, message: String, reportErrors: Boolean, cause: Throwable? = null) {
  if (!reportErrors) {
    return
  }
  logger<ActionManager>().error(PluginException("$message (module=$module)", cause, module.pluginId))
}