// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide.impl.legacyBridge.module

import com.intellij.openapi.application.backgroundWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.PROJECT_LOADED_FROM_CACHE_BUT_HAS_NO_MODULES
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.WorkspaceModelTopics
import com.intellij.platform.backend.workspace.impl.WorkspaceModelInternal
import com.intellij.platform.diagnostic.telemetry.helpers.Milliseconds
import com.intellij.platform.diagnostic.telemetry.helpers.MillisecondsMeasurer
import com.intellij.platform.diagnostic.telemetry.impl.span
import com.intellij.platform.eel.provider.getEelMachine
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.workspaceModel.ide.JpsGlobalModelSynchronizer
import com.intellij.workspaceModel.ide.JpsProjectLoadedListener
import com.intellij.workspaceModel.ide.impl.GlobalWorkspaceModel
import com.intellij.workspaceModel.ide.impl.WorkspaceModelImpl
import com.intellij.workspaceModel.ide.impl.jps.serialization.JpsProjectModelSynchronizer
import com.intellij.workspaceModel.ide.impl.jpsMetrics
import com.intellij.workspaceModel.ide.impl.jsonDump.DumpWorkspaceEntitiesWsmChangeListener
import com.intellij.workspaceModel.ide.impl.legacyBridge.library.ProjectLibraryTableBridgeImpl
import com.intellij.workspaceModel.ide.impl.legacyBridge.module.ModuleManagerBridgeImpl.Companion.moduleMap
import com.intellij.workspaceModel.ide.legacyBridge.ModuleDependencyIndex
import io.opentelemetry.api.metrics.Meter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus

private val LOG: Logger
  get() = logger<ModuleBridgeLoaderService>()

private val moduleLoadingTimeMs = MillisecondsMeasurer().also { setupOpenTelemetryReporting(jpsMetrics.meter) }

private fun setupOpenTelemetryReporting(meter: Meter) {
  val modulesLoadingTimeCounter = meter.counterBuilder("workspaceModel.moduleBridgeLoader.loading.modules.ms").buildObserver()

  meter.batchCallback(
    {
      modulesLoadingTimeCounter.record(moduleLoadingTimeMs.asMilliseconds())
    },
    modulesLoadingTimeCounter
  )
}

@ApiStatus.Internal
@Service(Service.Level.PROJECT)
class ModuleBridgeLoaderService {
  suspend fun loadForProject(project: Project) {
      coroutineScope {
          project.serviceAsync<DumpWorkspaceEntitiesWsmChangeListener>()
          val projectModelSynchronizer = project.serviceAsync<JpsProjectModelSynchronizer>()
          val workspaceModel = project.serviceAsync<WorkspaceModel>() as WorkspaceModelImpl

          launch {
              readAction {
                  ProjectRootManager.getInstance(project)
              }
          }

          val start = Milliseconds.now()

          val globalWorkspaceModel = GlobalWorkspaceModel.getInstanceAsync(project.getEelMachine())
          globalWorkspaceModel.registerInitializingProjectForUpdatesFromGlobalModel(project)

          val globalWsmAppliedToProjectWsm = if (workspaceModel.loadedFromCache) CompletableDeferred<Project>() else null
          val initFacetsAfterTrackedLibraries = Registry.`is`("ide.workspace.model.facets.init.after.tracked.libraries", true)
          try {
              if (globalWsmAppliedToProjectWsm != null) {
                  span("modules loading with cache") {
                      LOG.info("Workspace model loaded from cache.")
                      if (projectModelSynchronizer.hasNoSerializedJpsModules()) {
                          LOG.warn(
                              "Loaded from cache, but no serialized modules found. " +
                                      "Workspace model cache will be ignored, project structure will be recreated."
                          )
                          workspaceModel.ignoreCache() // sets `WorkspaceModelImpl#loadedFromCache` to `false`
                          project.putUserData(PROJECT_LOADED_FROM_CACHE_BUT_HAS_NO_MODULES, true)
                      }
                      loadModules(
                          project = project,
                          targetBuilder = null,
                          targetUnloadedEntitiesBuilder = null,
                          workspaceModel = workspaceModel,
                          globalWsmAppliedToProjectWsm = globalWsmAppliedToProjectWsm,
                      )
                  }
                  // without global libraries and SDKs on either side there is nothing to sync, and the write lock would stall the EDT
                  if (globalWorkspaceModel.hasStateToApplyToProject(workspaceModel)) {
                      backgroundWriteAction {
                          try {
                              globalWorkspaceModel.applyStateToProject(project)
                          } finally {
                              if (!initFacetsAfterTrackedLibraries) {
                                  globalWsmAppliedToProjectWsm.complete(project)
                              }
                          }
                      }
                  } else if (!initFacetsAfterTrackedLibraries) {
                      globalWsmAppliedToProjectWsm.complete(project)
                  }
                  // The delayed sync with the disk skips a start that ignores the cache, so this start syncs here.
                  if (!workspaceModel.loadedFromCache) {
                      val projectEntities = projectModelSynchronizer.loadProjectToEmptyStorage(project, workspaceModel)
                      projectModelSynchronizer.applyLoadedStorage(projectEntities, workspaceModel)
                      project.messageBus.syncPublisher(JpsProjectLoadedListener.LOADED).loaded()
                  }
              } else {
                  LOG.info("Workspace model loaded without cache. Loading real project state into workspace model. ${Thread.currentThread()}")
                  val projectSyncJob = launch {
                      val projectEntities = span("modules loading without cache") {
                          val projectEntities = projectModelSynchronizer.loadProjectToEmptyStorage(project, workspaceModel)
                          loadModules(
                              project = project,
                              targetBuilder = projectEntities?.builder,
                              targetUnloadedEntitiesBuilder = projectEntities?.unloadedEntitiesBuilder,
                              workspaceModel = workspaceModel,
                          )
                          projectEntities
                      }
                      if (projectEntities?.builder != null) {
                          @Suppress("DEPRECATION")
                          project.serviceAsync<WorkspaceModelTopics>().notifyModulesAreLoaded()
                      }
                      projectModelSynchronizer.applyLoadedStorage(projectEntities, workspaceModel)
                      project.messageBus.syncPublisher(JpsProjectLoadedListener.LOADED).loaded()
                  }

                  // Set the project synchronization job on the global synchronizer to prevent race conditions
                  JpsGlobalModelSynchronizer.getInstance().setProjectSynchronizationJob(projectSyncJob)
              }

              span("tracked libraries setup") {
                  val moduleDependencyIndex = coroutineScope {
                      // required for setupTrackedLibrariesAndJdks - make sure that it is created to avoid blocking of EDT
                      launch { serviceAsync<ProjectJdkTable>() }
                      project.serviceAsync<ProjectRootManager>()
                      ModuleDependencyIndex.getInstance(project)
                  }
                  // a project without modules has no dependencies to track; modules added later are tracked by the model change listener
                  if (workspaceModel.currentSnapshot.entities(ModuleEntity::class.java).any()) {
                      backgroundWriteAction {
                          moduleDependencyIndex.setupTrackedLibrariesAndJdks()
                      }
                  }
              }
          }
          finally {
              // the facet initialization holds the write intent on the EDT, so it starts after the write actions above
              globalWsmAppliedToProjectWsm?.complete(project)
          }

          moduleLoadingTimeMs.addElapsedTime(start)
      }

    @Suppress("DEPRECATION")
    project.serviceAsync<WorkspaceModelTopics>().notifyModulesAreLoaded()
  }
}

private suspend fun loadModules(
    project: Project,
    workspaceModel: WorkspaceModelImpl,
    targetBuilder: MutableEntityStorage?,
    targetUnloadedEntitiesBuilder: MutableEntityStorage?,
    globalWsmAppliedToProjectWsm: CompletableDeferred<Project>? = null,
) {
    span("modules instantiation") {
        val moduleManager = project.serviceAsync<ModuleManager>() as ModuleManagerBridgeImpl
        if (targetBuilder != null && targetUnloadedEntitiesBuilder != null) {
            val (modulesToLoad, modulesToUnload) = moduleManager.calculateUnloadModules(targetBuilder, targetUnloadedEntitiesBuilder)
            moduleManager.updateUnloadedStorage(modulesToLoad, modulesToUnload)
        }

        val entities = if (targetBuilder != null) {
            targetBuilder.entities(ModuleEntity::class.java).toList()
        }
        else {
            // A module created before this load has a bridge already. A second bridge would take over its mapping and orphan the first one.
            val storage = moduleManager.entityStore.current
            storage.entities(ModuleEntity::class.java).filter { storage.moduleMap.getDataByEntity(it) == null }.toList()
        }
        val unloadedEntities = (targetUnloadedEntitiesBuilder
            ?: (project.serviceAsync<WorkspaceModel>() as WorkspaceModelInternal).currentSnapshotOfUnloadedEntities)
            .entities(ModuleEntity::class.java)
            .toList()
        moduleManager.loadModules(
            loadedEntities = entities,
            unloadedEntities = unloadedEntities,
            targetBuilder = targetBuilder,
            initializeFacets = workspaceModel.loadedFromCache,
            globalWsmAppliedToProjectWsm
        )
    }

    span("libraries instantiation") {
        (serviceAsync<LibraryTablesRegistrar>().getLibraryTable(project) as ProjectLibraryTableBridgeImpl)
            .loadLibraries(targetBuilder, workspaceModel)
    }
}