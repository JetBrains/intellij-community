// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.components

import com.intellij.configurationStore.deserialize
import com.intellij.configurationStore.jdomSerializer
import com.intellij.configurationStore.serializeObjectInto
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.JDOMUtil
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.entities.CustomImlComponentEntity
import com.intellij.platform.workspace.jps.entities.CustomImlComponentEntityBuilder
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleEntityBuilder
import com.intellij.platform.workspace.jps.entities.customImlComponent
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.util.xmlb.Constants
import com.intellij.workspaceModel.ide.legacyBridge.WorkspaceModelLegacyBridge
import org.jdom.Element
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap

private const val COMPONENT_ELEMENT: String = "component"

internal class CustomImlComponentServiceImpl(
  private val project: Project,
) : CustomImlComponentService {

  private val legacyBridge = WorkspaceModelLegacyBridge.getInstance(project)

  /** Guards against log spam: [getComponentValue] re-deserializes on every read, so a corrupt component is reported once. */
  private val reportedDeserializationFailures = ConcurrentHashMap.newKeySet<String>()

  override fun <T> getComponentValue(module: Module, componentName: String, componentClass: Class<T>): T? {
    val moduleEntity = legacyBridge.findModuleEntity(module) ?: return null
    val component = moduleEntity.customImlComponent?.components?.get(componentName)
    if (component != null) {
      return deserializeComponent(module, componentName, componentClass) { JDOMUtil.load(component) }
    }
    if (module.canStoreSettings()) {
      return null
    }
    val componentTag = TransientModuleImlComponentsStorage.getInstance(project).getComponent(module.name, componentName) ?: return null
    return deserializeComponent(module, componentName, componentClass) { componentTag }
  }

  /** A corrupt or outdated stored value must not break every reader. */
  private fun <T> deserializeComponent(
    module: Module,
    componentName: String,
    componentClass: Class<T>,
    componentTag: () -> Element,
  ): T? {
    return try {
      componentTag().deserialize(componentClass)
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      if (reportedDeserializationFailures.add("${module.name}#$componentName")) {
        thisLogger().warn("Cannot deserialize custom iml component '$componentName' for module '${module.name}'; falling back to default", e)
      }
      null
    }
  }

  override suspend fun <T> setComponentValue(module: Module, componentName: String, component: T) {
    val moduleEntity = legacyBridge.findModuleEntity(module) ?: return
    val componentTag = serializeComponent(componentName, component)
    updateTransientStorage(module, componentName, componentTag)
    project.workspaceModel.update("Update component: $componentName",
                                  prepareUpdater(moduleEntity, componentTag))
  }

  override fun <T> setComponentValueBlocking(module: Module, componentName: String, component: T) {
    val moduleEntity = legacyBridge.findModuleEntity(module) ?: return
    val componentTag = serializeComponent(componentName, component)
    updateTransientStorage(module, componentName, componentTag)
    project.workspaceModel.updateProjectModel("Update component: $componentName",
                                              prepareUpdater(moduleEntity, componentTag))
  }

  private fun <T> serializeComponent(componentName: String, component: T): Element {
    val componentTag = Element(COMPONENT_ELEMENT)
    componentTag.setAttribute(Constants.NAME, componentName)
    serializeObjectInto(component as Any, componentTag, jdomSerializer.getDefaultSerializationFilter())
    return componentTag
  }

  /** The workspace model drops a module that cannot store settings, so its components persist here. */
  private fun updateTransientStorage(module: Module, componentName: String, componentTag: Element) {
    val storage = TransientModuleImlComponentsStorage.getInstance(project)
    if (module.canStoreSettings()) {
      storage.removeModule(module.name)
    }
    else {
      storage.setComponent(module.name, componentName, componentTag)
    }
  }

  private fun prepareUpdater(
    moduleEntity: ModuleEntity,
    componentTag: Element,
  ): (MutableEntityStorage) -> Unit {
    val componentName = componentTag.getAttributeValue(Constants.NAME)
    val rawContent = JDOMUtil.write(componentTag)
    val entity = moduleEntity.customImlComponent
    val newComponent = mapOf(componentName to rawContent)

    return { storage ->
      if (entity != null) {
        storage.modifyEntity(CustomImlComponentEntityBuilder::class.java, entity) {
          components += newComponent
        }
      }
      else {
        val newEntity = CustomImlComponentEntity(newComponent, moduleEntity.entitySource)
        storage.modifyEntity(ModuleEntityBuilder::class.java, moduleEntity) {
          customImlComponent = newEntity
        }
      }
    }
  }
}
