// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.service.syncAction.impl.contributors

import com.intellij.platform.externalSystem.impl.workspaceModel.ExternalProjectEntity
import com.intellij.platform.workspace.jps.entities.ContentRootEntity
import com.intellij.platform.workspace.jps.entities.ExternalSystemModuleOptionsEntity
import com.intellij.platform.workspace.jps.entities.ExternalSystemModuleOptionsEntityBuilder
import com.intellij.platform.workspace.jps.entities.InheritedSdkDependency
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleEntityBuilder
import com.intellij.platform.workspace.jps.entities.ModuleSourceDependency
import com.intellij.platform.workspace.jps.entities.exModuleOptions
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.ImmutableEntityStorage
import com.intellij.platform.workspace.storage.toBuilder
import org.jetbrains.plugins.gradle.model.ExternalProject
import org.jetbrains.plugins.gradle.model.GradleLightBuild
import org.jetbrains.plugins.gradle.model.GradleLightProject
import org.jetbrains.plugins.gradle.model.projectModel.GradleBuildEntity
import org.jetbrains.plugins.gradle.model.projectModel.GradleBuildEntityBuilder
import org.jetbrains.plugins.gradle.model.projectModel.GradleExternalProjectEntity
import org.jetbrains.plugins.gradle.model.projectModel.GradleExternalProjectEntityBuilder
import org.jetbrains.plugins.gradle.model.projectModel.GradleProjectEntity
import org.jetbrains.plugins.gradle.model.projectModel.GradleProjectEntityBuilder
import org.jetbrains.plugins.gradle.model.projectModel.gradleBuilds
import org.jetbrains.plugins.gradle.model.projectModel.gradleInfo
import org.jetbrains.plugins.gradle.service.project.GradleProjectResolverUtil
import org.jetbrains.plugins.gradle.service.project.ProjectResolverContext
import org.jetbrains.plugins.gradle.service.syncAction.GradleEntitySource
import org.jetbrains.plugins.gradle.service.syncAction.GradleSyncContributor
import org.jetbrains.plugins.gradle.service.syncAction.GradleSyncPhase
import org.jetbrains.plugins.gradle.service.syncAction.buildUrl
import org.jetbrains.plugins.gradle.service.syncAction.impl.bridge.GradleBridgeEntitySource
import org.jetbrains.plugins.gradle.service.syncAction.projectUrl
import org.jetbrains.plugins.gradle.service.syncAction.virtualFileUrl
import org.jetbrains.plugins.gradle.util.GradleConstants

internal class GradleContentRootSyncContributor : GradleSyncContributor {

  override val name: String = "Gradle Content Root"

  override val phase: GradleSyncPhase = GradleSyncPhase.PROJECT_MODEL_PHASE

  override suspend fun createProjectModel(
    context: ProjectResolverContext,
    storage: ImmutableEntityStorage,
  ): ImmutableEntityStorage {
    val builder = storage.toBuilder()

    val entitySource = GradleProjectModelEntitySource(context.projectPath, phase)
    // for entities that will be replaced in Data Services (e.g., ModuleEntity)
    val bridgeEntitySource = GradleContentRootEntitySource(context.projectPath, phase)

    builder addEntity ExternalProjectEntity(context.externalProjectPath, entitySource) {
      gradleBuilds = context.allBuilds.map { buildModel ->
        createGradleBuildEntity(buildModel, context, entitySource, bridgeEntitySource)
      }
      gradleInfo = createGradleExternalProjectEntity(context, entitySource)
    }

    return builder.toSnapshot()
  }
  
  private fun createGradleExternalProjectEntity(
    context: ProjectResolverContext,
    entitySource: EntitySource,
  ): GradleExternalProjectEntityBuilder = GradleExternalProjectEntity(
    gradleVersion = context.gradleVersion.version,
    entitySource = entitySource
  )

  private fun createModuleEntity(
    projectModel: GradleLightProject,
    context: ProjectResolverContext,
    bridgeEntitySource: GradleContentRootEntitySource
  ): ModuleEntityBuilder? {
    val externalProject = context.getProjectModel(projectModel, ExternalProject::class.java) ?: return null
    return ModuleEntity(
      name = GradleProjectResolverUtil.getHolderModuleName(context, projectModel, externalProject),
      entitySource = bridgeEntitySource,
      dependencies = listOf(
        InheritedSdkDependency,
        ModuleSourceDependency
      )
    ) {
      exModuleOptions = createModuleOptionsEntity(context, externalProject, bridgeEntitySource)
      contentRoots = listOf(
        ContentRootEntity(
          url = context.virtualFileUrl(projectModel.projectDirectory),
          entitySource = bridgeEntitySource,
          excludedPatterns = emptyList()
        )
      )
    }
  }

  private fun createModuleOptionsEntity(
    context: ProjectResolverContext,
    externalProject: ExternalProject,
    entitySource: EntitySource,
  ): ExternalSystemModuleOptionsEntityBuilder {
    return ExternalSystemModuleOptionsEntity(
      entitySource = entitySource
    ) {
      externalSystem = GradleConstants.SYSTEM_ID.id
      linkedProjectId = GradleProjectResolverUtil.getModuleId(context, externalProject)
      linkedProjectPath = externalProject.projectDir.path
      rootProjectPath = context.projectPath

      externalSystemModuleGroup = externalProject.group
      externalSystemModuleVersion = externalProject.version
      externalSystemModuleType = null
    }
  }

  private data class GradleContentRootEntitySource(
    override val projectPath: String,
    override val phase: GradleSyncPhase,
  ) : GradleBridgeEntitySource

  private fun createGradleBuildEntity(
    buildModel: GradleLightBuild,
    context: ProjectResolverContext,
    entitySource: GradleProjectModelEntitySource,
    bridgeEntitySource: GradleContentRootEntitySource,
  ): GradleBuildEntityBuilder = GradleBuildEntity(
    name = buildModel.name,
    url = buildModel.buildUrl(context),
    entitySource = entitySource
  ) {
    projects = buildModel.projects.map { projectModel ->
      createGradleProjectEntity(projectModel, context, entitySource, bridgeEntitySource)
    }
  }

  private fun createGradleProjectEntity(
    projectModel: GradleLightProject,
    context: ProjectResolverContext,
    entitySource: GradleProjectModelEntitySource,
    bridgeEntitySource: GradleContentRootEntitySource,
  ): GradleProjectEntityBuilder = GradleProjectEntity(
    name = projectModel.name,
    path = projectModel.path,
    identityPath = projectModel.identityPath,
    url = projectModel.projectUrl(context),
    linkedProjectId = GradleProjectResolverUtil.getModuleId(context, projectModel),
    entitySource = entitySource
  ) {
    module = createModuleEntity(projectModel, context, bridgeEntitySource)
  }

  private data class GradleProjectModelEntitySource(
    override val projectPath: String,
    override val phase: GradleSyncPhase,
  ) : GradleEntitySource
}