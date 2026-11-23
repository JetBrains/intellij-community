// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution

import com.intellij.execution.entities.AlternativeJreSdksEntity
import com.intellij.execution.entities.AlternativeJreSdksEntitySource
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.workspace.jps.entities.SdkId
import com.intellij.platform.workspace.storage.MutableEntityStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.annotations.ApiStatus

/**
 * Keeps the [AlternativeJreSdksEntity] of the project equal to the SDKs that the run configurations use as an alternative JRE.
 * The entity refers to these SDKs, so the file index registers their roots.
 *
 * The entity exists only while the registry key `index.run.configuration.jre` is on.
 */
@ApiStatus.Internal
@Service(Service.Level.PROJECT)
class AlternativeJreSdksSynchronizer(private val project: Project, private val coroutineScope: CoroutineScope) {
  private val mutex = Mutex()

  init {
    project.messageBus.connect(coroutineScope).subscribe(RunManagerListener.TOPIC, object : RunManagerListener {
      override fun runConfigurationAdded(settings: RunnerAndConfigurationSettings) {
        syncIfEnabled()
      }

      override fun runConfigurationRemoved(settings: RunnerAndConfigurationSettings) {
        syncIfEnabled()
      }

      override fun runConfigurationChanged(settings: RunnerAndConfigurationSettings) {
        syncIfEnabled()
      }

      override fun stateLoaded(runManager: RunManager, isFirstLoadState: Boolean) {
        syncIfEnabled()
      }
    })
    // A run configuration names its alternative JRE, so an SDK that appears later or gets another name changes the result.
    val applicationConnection = ApplicationManager.getApplication().messageBus.connect(coroutineScope)
    applicationConnection.subscribe(ProjectJdkTable.JDK_TABLE_TOPIC, object : ProjectJdkTable.Listener {
      override fun jdkAdded(jdk: Sdk) {
        syncIfEnabled()
      }

      override fun jdkRemoved(jdk: Sdk) {
        syncIfEnabled()
      }

      override fun jdkNameChanged(jdk: Sdk, previousName: String) {
        syncIfEnabled()
      }
    })
  }

  private fun syncIfEnabled() {
    if (AlternativeSdkRootsProvider.shouldIndexAlternativeJre()) {
      scheduleSync()
    }
  }

  /**
   * Starts an update of the entity. When the returned job completes, the entity matches the run configurations and the SDK table
   * that the update read.
   */
  fun scheduleSync(): Job = coroutineScope.launch {
    mutex.withLock { sync() }
  }

  private suspend fun sync() {
    val sdks = AlternativeSdkRootsProvider.getAdditionalProjectJdksToIndex(project)
      .map { SdkId(it.name, it.sdkType.name) }
      .distinct()
      // A stable order, so an unchanged set of SDKs gives an equal entity and no update.
      .sortedWith(compareBy({ it.type }, { it.name }))
    val workspaceModel = project.serviceAsync<WorkspaceModel>()
    val current = workspaceModel.currentSnapshot.entities(AlternativeJreSdksEntity::class.java).map { it.sdks }.toList()
    if (current == listOfNotNull(sdks.ifEmpty { null })) return

    val builder = MutableEntityStorage.create()
    if (sdks.isNotEmpty()) {
      builder.addEntity(AlternativeJreSdksEntity(sdks, AlternativeJreSdksEntitySource))
    }
    workspaceModel.update("Update alternative JRE SDKs") { storage ->
      storage.replaceBySource({ it is AlternativeJreSdksEntitySource }, builder)
    }
  }
}

/**
 * Updates the [AlternativeJreSdksEntity] when the project opens. The run configurations and the SDK table can change while the
 * project is closed, and the registry key can go off, which leaves a stale entity in the workspace model cache.
 */
internal class AlternativeJreSdksStartupActivity : ProjectActivity {
  override suspend fun execute(project: Project) {
    project.serviceAsync<AlternativeJreSdksSynchronizer>().scheduleSync()
  }
}
