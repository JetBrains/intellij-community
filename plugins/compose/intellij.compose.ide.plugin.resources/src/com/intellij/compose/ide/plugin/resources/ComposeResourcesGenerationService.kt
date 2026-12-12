// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compose.ide.plugin.resources

import com.intellij.compose.ide.plugin.resources.psi.ComposeResourcesPsiChangesListener
import com.intellij.compose.ide.plugin.resources.psi.generateAccessorsFrom
import com.intellij.compose.ide.plugin.resources.resolveExtensions.ComposeResourcesResolveExtensionFileCacheService
import com.intellij.compose.ide.plugin.resources.resolveExtensions.isResolveExtensionFileGenerationEnabled
import com.intellij.compose.ide.plugin.shared.ComposeIdeBundle
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.smartReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.externalSystem.service.project.manage.ExternalProjectsManager
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.platform.util.coroutines.flow.debounceBatch
import com.intellij.psi.PsiManager
import com.intellij.util.concurrency.annotations.RequiresReadLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.annotations.TestOnly
import kotlin.time.Duration.Companion.milliseconds

/**
 * Service responsible for handling the generation of Compose resource-related Gradle tasks.
 * This service listens to virtual file system (VFS) changes and triggers tasks to generate necessary
 * Compose resources files for corresponding modules and source sets.
 *
 */
@Service(Service.Level.PROJECT)
internal class ComposeResourcesGenerationService(private val project: Project, private val scope: CoroutineScope) : Disposable {
  private val notificationService = ComposeResourcesNotificationService.getInstance(project)
  private val generationMutex = Mutex()

  private val composeResourcesPsiChangesFlow = MutableSharedFlow<ComposeResourcesData>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  @TestOnly
  val composeResourcesPsiChanges = composeResourcesPsiChangesFlow.asSharedFlow() // only used to test psi changes listener

  fun tryEmit(composeResourcesData: ComposeResourcesData) = composeResourcesPsiChangesFlow.tryEmit(composeResourcesData)

  /**
   * Handles PSI changes related to Compose resources by collecting and processing them in chunks.
   */
  private suspend fun handleComposeResourcesPsiChanges() =
    composeResourcesPsiChangesFlow
      .debounceBatch(950.milliseconds)
      .collectLatest { eventsChunk ->
        generateChangedAccessors(eventsChunk.toSet())
      }

  internal suspend fun generateChangedAccessors(changed: Set<ComposeResourcesData>) = generationMutex.withLock {
    val groups: Set<ComposeResourcesData> = if (isResolveExtensionFileGenerationEnabled) {
      readAction {
        val provider = ComposeResourcesDataProvider.findProviderForProject(project) ?: return@readAction emptySet()
        val modules = ModuleManager.getInstance(project)
        val owners = changed.mapNotNullTo(mutableSetOf()) { it.sourceModule }
        owners.mapNotNullTo(mutableSetOf()) { owner ->
          val module = modules.findModuleByName(owner.name) ?: return@mapNotNullTo null
          provider.getComposeDataForModule(module)?.takeIf { it.sourceModule == owner }
        }
      }
    }
    else changed
    project.generateAccessorsFrom(groups, ::notifyGenerationError)
  }

  internal fun scheduleComposeResourceAccessorGenerationWhenSmart(afterImport: Boolean = false) {
    ExternalProjectsManager.getInstance(project).runWhenInitialized {
      scope.launch {
        generationMutex.withLock {
          if (afterImport) project.service<ComposeResourcesResolveExtensionFileCacheService>().clearAll()
          val groups = smartReadAction(project) { getAllComposeResourcesData() }.ifEmpty { return@launch }
          project.generateAccessorsFrom(groups, ::notifyGenerationError)
        }
      }
    }
  }

  private fun notifyGenerationError(error: IllegalStateException) {
    notificationService.notifyError(
      ComposeIdeBundle.message("compose.resources.name"),
      error.message ?: ComposeIdeBundle.message("compose.resources.unknown.error"),
    )
  }

  @RequiresReadLock
  internal fun getAllComposeResourcesData(): Set<ComposeResourcesData> =
    ComposeResourcesDataProvider.findProviderForProject(project)
      ?.getAllComposeData(project)
      ?.toSet()
      .orEmpty()


  companion object {
    fun getInstance(project: Project): ComposeResourcesGenerationService = project.service()
  }

  /** Handle PSI changes related to Compose resource changes */
  internal class ComposeResourcesWatcherActivity : ProjectActivity {
    override suspend fun execute(project: Project) {
      // in unit test mode, activities can block project opening and cause timeouts
      if (ApplicationManager.getApplication().isUnitTestMode) return
      if (ModuleManager.getInstance(project).modules.isEmpty()) return
      val composeResourcesGenerationService = project.service<ComposeResourcesGenerationService>()
      PsiManager.getInstance(project).addPsiTreeChangeListener(ComposeResourcesPsiChangesListener(project), composeResourcesGenerationService)

      if (isResolveExtensionFileGenerationEnabled) {
        composeResourcesGenerationService.scheduleComposeResourceAccessorGenerationWhenSmart()
      }

      composeResourcesGenerationService.handleComposeResourcesPsiChanges()
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  override fun dispose() {
    composeResourcesPsiChangesFlow.resetReplayCache()
  }
}
