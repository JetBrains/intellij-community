// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide

import com.intellij.platform.workspace.jps.JpsImportedEntitySource
import com.intellij.platform.workspace.jps.entities.ContentRootEntity
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.storage.EntityStorage
import com.intellij.workspaceModel.core.fileIndex.DependencyDescription
import com.intellij.workspaceModel.core.fileIndex.WorkspaceFileIndexContributor
import com.intellij.workspaceModel.core.fileIndex.WorkspaceFileKind
import com.intellij.workspaceModel.core.fileIndex.WorkspaceFileSetRegistrar
import com.intellij.workspaceModel.core.fileIndex.impl.CustomFileSetWithWatchRootData
import com.intellij.workspaceModel.ide.impl.legacyBridge.module.ModuleManagerBridgeImpl

internal class ModuleEntityImlFileIndexContributor : WorkspaceFileIndexContributor<ModuleEntity> {
  override val entityClass: Class<ModuleEntity>
    get() = ModuleEntity::class.java

  override val dependenciesOnOtherEntities: List<DependencyDescription<ModuleEntity>> = listOf(
    DependencyDescription.OnChild(ContentRootEntity::class.java) { it.module },
  )

  override fun registerFileSets(entity: ModuleEntity, registrar: WorkspaceFileSetRegistrar, storage: EntityStorage) {
    if ((entity.entitySource as? JpsImportedEntitySource)?.storedExternally == true) return
    val imlUrl = ModuleManagerBridgeImpl.getModuleVirtualFileUrl(entity) ?: return
    val contentRootUrls = entity.contentRoots.mapTo(HashSet()) { it.url }
    if (generateSequence(imlUrl.parent) { it.parent }.any { it in contentRootUrls }) return

    registrar.registerNonRecursiveFileSet(imlUrl, WorkspaceFileKind.CUSTOM, entity, ModuleImlWatchRootData)
  }
}

private object ModuleImlWatchRootData : CustomFileSetWithWatchRootData
