// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.core.fileIndex.impl

import com.intellij.platform.workspace.jps.entities.ImportedProjectSdkEntity
import com.intellij.platform.workspace.jps.entities.SdkEntity
import com.intellij.platform.workspace.jps.entities.SdkId
import com.intellij.platform.workspace.jps.entities.SdkRootTypeId
import com.intellij.platform.workspace.jps.entities.effectiveProjectSdk
import com.intellij.platform.workspace.storage.EntityStorage
import com.intellij.platform.workspace.storage.VersionedStorageChange
import com.intellij.platform.workspace.storage.instrumentation.EntityStorageInstrumentationApi
import com.intellij.platform.workspace.storage.instrumentation.instrumentation
import com.intellij.workspaceModel.core.fileIndex.DependencyDescription
import com.intellij.workspaceModel.core.fileIndex.WorkspaceFileIndexContributor
import com.intellij.workspaceModel.core.fileIndex.WorkspaceFileKind
import com.intellij.workspaceModel.core.fileIndex.WorkspaceFileSetRegistrar
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
fun EntityStorage.isProjectSdk(entity: SdkEntity): Boolean = effectiveProjectSdk == entity.symbolicId

/** An [ImportedProjectSdkEntity] that an explicit project SDK overrides does not use its SDK. */
@ApiStatus.Internal
@OptIn(EntityStorageInstrumentationApi::class)
fun EntityStorage.isSdkUsed(id: SdkId): Boolean {
  return effectiveProjectSdk == id || instrumentation.hasReferrersExcept(id, ImportedProjectSdkEntity::class.java)
}

/** The imported SDK keeps a reference even when a user selects a different SDK. */
internal fun VersionedStorageChange.forEachChangedImportedSdk(process: (SdkId) -> Unit) {
  val before = storageBefore.entities(ImportedProjectSdkEntity::class.java).firstOrNull()?.sdk
  val after = storageAfter.entities(ImportedProjectSdkEntity::class.java).firstOrNull()?.sdk
  if (before != null && storageBefore.isSdkUsed(before) != storageAfter.isSdkUsed(before)) process(before)
  if (after != null && after != before && storageBefore.isSdkUsed(after) != storageAfter.isSdkUsed(after)) process(after)
}

class SdkEntityFileIndexContributor : WorkspaceFileIndexContributor<SdkEntity> {

  override val entityClass: Class<SdkEntity>
    get() = SdkEntity::class.java

  override fun registerFileSets(entity: SdkEntity, registrar: WorkspaceFileSetRegistrar, storage: EntityStorage) {
    if (!storage.isSdkUsed(entity.symbolicId)) {
      return
    }
    val compiledRootsData = SdkRootFileSetData(entity.symbolicId)
    val sourceRootFileSetData = SdkSourceRootFileSetData(entity.symbolicId)

    for (root in entity.roots) {
      when (root.type) {
        SdkRootTypeId.CLASSES -> registrar.registerFileSet(root.url, WorkspaceFileKind.EXTERNAL, entity, compiledRootsData)
        SdkRootTypeId.SOURCES -> registrar.registerFileSet(root.url, WorkspaceFileKind.EXTERNAL_SOURCE, entity,
                                                                      sourceRootFileSetData)
        else -> {}
      }
    }
  }

  override val dependenciesOnOtherEntities: List<DependencyDescription<SdkEntity>>
    get() = listOf(
      DependencyDescription.OnReference(SdkId::class.java),
    )

  internal open class SdkSourceRootFileSetData(
    sdkId: SdkId,
  ) : SdkRootFileSetData(sdkId), ModuleOrLibrarySourceRootData

  internal open class SdkRootFileSetData(override val sdkId: SdkId) : JvmPackageRootDataInternal, SdkFileSetData {
    override val packagePrefix: String = ""
  }
}

/**
 * Marker for file sets that belong to an SDK.
 *
 * Unlike [SdkEntityFileIndexContributor.SdkRootFileSetData] this interface does NOT extend [JvmPackageRootDataInternal],
 * so implementors that only need SDK attribution (e.g. external annotation roots) can be recognized as SDK file sets
 * without making the root participate in JVM package resolution.
 */
@ApiStatus.Internal
interface SdkFileSetData : SkipAddingToWatchedRootsData {
  val sdkId: SdkId
}
