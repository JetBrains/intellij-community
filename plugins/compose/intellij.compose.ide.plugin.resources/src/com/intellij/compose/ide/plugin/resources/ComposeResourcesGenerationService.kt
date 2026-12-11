// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compose.ide.plugin.resources

import com.intellij.compose.ide.plugin.resources.resolveExtensions.isResolveExtensionFileGenerationEnabled
import com.intellij.compose.ide.plugin.resources.psi.ComposeResourcesPsiChangesListener
import com.intellij.compose.ide.plugin.resources.psi.generateAccessorsFrom
import com.intellij.compose.ide.plugin.shared.ComposeIdeBundle
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.externalSystem.service.project.manage.ExternalProjectsManager
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.vfs.findVirtualFileOrDirectory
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
        val changedComposeResourcesDirs = eventsChunk.toSet()
        try {
          project.generateAccessorsFrom(changedComposeResourcesDirs)
        }
        catch (e: IllegalStateException) {
          notificationService.notifyError(
            ComposeIdeBundle.message("compose.resources.name"),
            e.message ?: ComposeIdeBundle.message("compose.resources.unknown.error"),
          )
        }
      }

  internal fun scheduleComposeResourceAccessorGenerationWhenSmart() {
    DumbService.getInstance(project).runWhenSmart {
      ExternalProjectsManager.getInstance(project).runWhenInitialized {
        scope.launch {
          val allComposeResourcesData = readAction { getAllComposeResourcesData() }.ifEmpty { return@launch }
          generateAccessorsSafe(allComposeResourcesData)
        }
      }
    }
  }

  @RequiresReadLock
  internal fun getAllComposeResourcesData(): Set<ComposeResourcesData> {
    val composeDataProvider = ComposeResourcesDataProvider.findProviderForProject(project) ?: return emptySet()
    val psiManager = PsiManager.getInstance(project)
    return project
      .getAllComposeResourcesDirs()
      .mapNotNull { composeResourcesDir ->
        composeResourcesDir.directoryPath.findVirtualFileOrDirectory()
          ?.let { psiManager.findDirectory(it) }
          ?.let { composeDataProvider.getComposeDataForResourceFolder(it) }
      }
      .toSet()
  }

  private suspend fun generateAccessorsSafe(data: Set<ComposeResourcesData>) {
    try {
      project.generateAccessorsFrom(data)
    }
    catch (e: IllegalStateException) {
      rethrowControlFlowException(e);
      notificationService.notifyError(
        ComposeIdeBundle.message("compose.resources.name"),
        e.message ?: ComposeIdeBundle.message("compose.resources.unknown.error"),
      )
    }
  }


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