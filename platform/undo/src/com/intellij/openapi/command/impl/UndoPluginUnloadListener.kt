// Copyright 2000-2027 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.command.impl

import com.intellij.ide.plugins.DynamicPluginListener
import com.intellij.ide.plugins.cl.PluginAwareClassLoader
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.project.ProjectManager

/**
 * Drops the editor states of the files and the editors of unloaded modules from the undo history.
 * A command records the state of the current editor, also when it changes the document of another file. So the history of
 * that document keeps a light file of a plugin, such as the file of its editor tab, and the class loader of the plugin.
 *
 * It listens to [pluginsUnloaded], not to the per-plugin events: a content module of a plugin that stays loaded
 * publishes no [DynamicPluginListener.pluginUnloaded], and only the class loader state names its unload.
 */
internal class UndoPluginUnloadListener : DynamicPluginListener {
  override fun pluginsUnloaded() {
    val managers = ProjectManager.getInstance().openProjects.map { UndoManager.getInstance(it) } + UndoManager.getGlobalInstance()
    for (manager in managers) {
      (manager as? UndoManagerImpl)?.dropEditorStatesOfClasses { isOfUnloadingModule(it) }
    }
  }
}

private fun isOfUnloadingModule(aClass: Class<*>): Boolean {
  return (aClass.classLoader as? PluginAwareClassLoader)?.state == PluginAwareClassLoader.UNLOAD_IN_PROGRESS
}
