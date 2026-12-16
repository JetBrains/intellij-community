// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.keymap.impl

import com.intellij.configurationStore.SchemeDataHolder
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.MouseShortcut
import com.intellij.openapi.actionSystem.Shortcut
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.keymap.Keymap
import com.intellij.openapi.keymap.KeymapManager
import com.intellij.openapi.options.SchemeState
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.SystemInfoRt
import org.jdom.Element
import org.jetbrains.annotations.ApiStatus
import java.awt.event.MouseEvent

private val IMPLICIT_GOTO_DECLARATION_SHORTCUT = MouseShortcut(MouseEvent.BUTTON2, 0, 1)

@ApiStatus.Internal
open class DefaultKeymapImpl(dataHolder: SchemeDataHolder<KeymapImpl>,
                             private val defaultKeymapManager: DefaultKeymap,
                             val plugin: PluginDescriptor) : KeymapImpl(dataHolder) {
  final override var canModify: Boolean
    get() = false
    set(_) {
      // ignore
    }

  override fun getSchemeState(): SchemeState = SchemeState.NON_PERSISTENT

  override fun getPresentableName(): @NlsSafe String = DefaultKeymap.getInstance().getKeymapPresentableName(this)

  override fun readExternal(keymapElement: Element,
                            actionIdToShortcuts: MutableMap<String, List<Shortcut>>,
                            actionBinding: (String) -> String?) {
    super.readExternal(keymapElement = keymapElement, actionIdToShortcuts = actionIdToShortcuts, actionBinding = actionBinding)

    if (hasImplicitShortcuts()) {
      addShortcut(actionId = IdeActions.ACTION_GOTO_DECLARATION,
                  shortcut = IMPLICIT_GOTO_DECLARATION_SHORTCUT,
                  actionIdToShortcuts = actionIdToShortcuts,
                  fromSettings = false,
                  actionBinding = actionBinding)
    }
  }

  override fun addImplicitShortcuts(actionIdToShortcuts: MutableMap<String, List<Shortcut>>, actionBinding: (String) -> String?) {
    if (hasImplicitShortcuts()) {
      doAddShortcut(actionBinding = actionBinding,
                    actionId = IdeActions.ACTION_GOTO_DECLARATION,
                    actionIdToShortcuts = actionIdToShortcuts,
                    shortcut = IMPLICIT_GOTO_DECLARATION_SHORTCUT)
    }
  }

  private fun hasImplicitShortcuts(): Boolean {
    return KeymapManager.DEFAULT_IDEA_KEYMAP == name && (SystemInfoRt.isWindows || SystemInfoRt.isMac)
  }

  // default keymap can have parent only in the defaultKeymapManager
  // also, it allows us to avoid dependency on KeymapManager (maybe not initialized yet)
  override fun findParentScheme(parentSchemeName: String): Keymap? = defaultKeymapManager.findScheme(parentSchemeName)
}
