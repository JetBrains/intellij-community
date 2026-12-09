// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.service.syncAction.impl.bridge

import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.service.project.IdeModifiableModelsProvider
import com.intellij.openapi.externalSystem.service.project.IdeModifiableModelsProviderImpl
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.exModuleOptions
import com.intellij.platform.workspace.jps.entities.modifyModuleEntity
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.entities
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.gradle.model.projectModel.GradleProjectEntity
import org.jetbrains.plugins.gradle.model.projectModel.modifyGradleProjectEntity

@ApiStatus.Internal
class ModuleToGradleProjectConnector : ProjectDataManager.ProjectDataImportExtension {

  override fun finalizeImportData(projectData: ProjectData?, modelsProvider: IdeModifiableModelsProvider) {
    val mutableStorage = (modelsProvider as? IdeModifiableModelsProviderImpl)?.actualStorageBuilder ?: return
    if (Registry.`is`("gradle.phased.sync.bridge.disabled")) return
    addGradleModuleEntities(mutableStorage)
  }

  private fun addGradleModuleEntities(mutableStorage: MutableEntityStorage) {
    val linkedProjectIdToModule = mutableStorage.entities<ModuleEntity>()
      .mapNotNull { it.exModuleOptions }
      .associate { it.linkedProjectId to it.module }

    for (gradleProjectEntity in mutableStorage.entities(GradleProjectEntity::class.java)) {
      val moduleEntity = linkedProjectIdToModule[gradleProjectEntity.linkedProjectId] ?: continue
      mutableStorage.modifyModuleEntity(moduleEntity) {
        mutableStorage.modifyGradleProjectEntity(gradleProjectEntity) {
          this@modifyGradleProjectEntity.module = this@modifyModuleEntity
        }
      }
    }
  }
}