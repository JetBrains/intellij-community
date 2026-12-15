// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:ApiStatus.Internal

package com.intellij.openapi.externalSystem.service.project.manage

import com.intellij.openapi.project.Project
import com.intellij.openapi.project.getExternalConfigurationDir
import com.intellij.openapi.project.isExternalStorageEnabled
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.JpsProjectConfigLocation
import com.intellij.platform.workspace.jps.entities.ImportedProjectSdkEntity
import com.intellij.platform.workspace.jps.entities.SdkId
import com.intellij.platform.workspace.jps.entities.modifyImportedProjectSdkEntity
import com.intellij.platform.workspace.jps.serialization.impl.JpsProjectEntitiesLoader
import com.intellij.platform.workspace.storage.impl.url.toVirtualFileUrl
import com.intellij.util.concurrency.annotations.RequiresWriteLock
import com.intellij.workspaceModel.ide.WsmSingletonEntityUtils
import com.intellij.workspaceModel.ide.getJpsProjectConfigLocation
import org.jetbrains.annotations.ApiStatus

@RequiresWriteLock
fun setImportedProjectSdk(project: Project, sdk: Sdk) {
  val model = project.workspaceModel
  val location = getJpsProjectConfigLocation(project, model.getVirtualFileUrlManager())
  if (location !is JpsProjectConfigLocation.DirectoryBased || !project.isExternalStorageEnabled) {
    val manager = ProjectRootManager.getInstance(project)
    if (manager.projectSdkName == null) manager.projectSdk = sdk
    return
  }

  val id = SdkId(sdk.name, sdk.sdkType.name)
  val imported = WsmSingletonEntityUtils.getSingleEntity(model.currentSnapshot, ImportedProjectSdkEntity::class.java)
  if (imported?.sdk == id) return

  model.updateProjectModel("Set imported project SDK to $id") { storage ->
    if (imported == null) {
      val root = project.getExternalConfigurationDir().toVirtualFileUrl(model.getVirtualFileUrlManager())
      val source = JpsProjectEntitiesLoader.createImportedProjectSdkSource(root, location)
      storage.addEntity(ImportedProjectSdkEntity(id, source))
    }
    else {
      storage.modifyImportedProjectSdkEntity(imported) { this.sdk = id }
    }
  }
}
