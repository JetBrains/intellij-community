// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.components

import com.intellij.openapi.project.Project
import org.jdom.Element

private const val MODULE_ELEMENT = "module"
private const val NAME_ATTRIBUTE = "name"

/**
 * Keeps the custom iml components of a module that cannot store settings,
 * for example the transient root module of a JetBrains Light workspace member.
 * [CustomImlComponentServiceImpl] writes here when
 * [com.intellij.openapi.module.Module.canStoreSettings] is false, so the values survive a restart.
 * A JetBrains Light member redirects the workspace file into the configuration directory,
 * so the component adds no file to the project directory there.
 */
@Service(Service.Level.PROJECT)
@State(name = "TransientModuleImlComponents", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
internal class TransientModuleImlComponentsStorage : PersistentStateComponent<Element> {
  private val lock = Any()

  /** Module name to component name to the `component` tag. */
  private val components = HashMap<String, HashMap<String, Element>>()

  fun getComponent(moduleName: String, componentName: String): Element? {
    synchronized(lock) {
      return components[moduleName]?.get(componentName)?.clone()
    }
  }

  fun setComponent(moduleName: String, componentName: String, component: Element) {
    val copy = component.clone()
    synchronized(lock) {
      components.computeIfAbsent(moduleName) { HashMap() }[componentName] = copy
    }
  }

  fun removeModule(moduleName: String) {
    synchronized(lock) {
      components.remove(moduleName)
    }
  }

  override fun getState(): Element {
    val state = Element("state")
    synchronized(lock) {
      for ((moduleName, moduleComponents) in components.entries.sortedBy { it.key }) {
        val moduleElement = Element(MODULE_ELEMENT).setAttribute(NAME_ATTRIBUTE, moduleName)
        for (component in moduleComponents.values.sortedBy { it.getAttributeValue(NAME_ATTRIBUTE) }) {
          moduleElement.addContent(component.clone())
        }
        state.addContent(moduleElement)
      }
    }
    return state
  }

  override fun loadState(state: Element) {
    synchronized(lock) {
      components.clear()
      for (moduleElement in state.getChildren(MODULE_ELEMENT)) {
        val moduleName = moduleElement.getAttributeValue(NAME_ATTRIBUTE) ?: continue
        val moduleComponents = HashMap<String, Element>()
        for (component in moduleElement.children) {
          val componentName = component.getAttributeValue(NAME_ATTRIBUTE) ?: continue
          moduleComponents[componentName] = component.clone()
        }
        components[moduleName] = moduleComponents
      }
    }
  }

  companion object {
    @JvmStatic
    fun getInstance(project: Project): TransientModuleImlComponentsStorage = project.service()
  }
}
