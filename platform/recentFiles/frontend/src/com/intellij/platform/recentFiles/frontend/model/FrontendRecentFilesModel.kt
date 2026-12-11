// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.recentFiles.frontend.model

import com.intellij.icons.AllIcons
import com.intellij.ide.ui.UISettings
import com.intellij.ide.vfs.VirtualFileId
import com.intellij.ide.vfs.virtualFile
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.diagnostic.trace
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.project.projectId
import com.intellij.platform.recentFiles.frontend.SwitcherVirtualFile
import com.intellij.platform.recentFiles.frontend.createFilesSearchRequestRequest
import com.intellij.platform.recentFiles.frontend.createFilesUpdateRequest
import com.intellij.platform.recentFiles.frontend.createHideFilesRequest
import com.intellij.platform.recentFiles.shared.FileChangeKind
import com.intellij.platform.recentFiles.shared.FileSwitcherApi
import com.intellij.platform.recentFiles.shared.RecentFileKind
import com.intellij.platform.recentFiles.shared.RecentFilesCoroutineScopeProvider
import com.intellij.platform.recentFiles.shared.RecentFilesEvent
import com.intellij.platform.recentFiles.shared.RecentFilesState
import com.intellij.platform.recentFiles.shared.SwitcherRpcDto
import com.intellij.platform.recentFiles.shared.isAllowedInRecentFilesModel
import com.intellij.platform.recentFiles.shared.isFileOfUnloadingPlugin
import com.intellij.platform.util.coroutines.childScope
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus

private val LOG by lazy { fileLogger() }

@Service(Service.Level.PROJECT)
@ApiStatus.Internal
class FrontendRecentFilesModel(private val project: Project) {
  private val modelUpdateScope = RecentFilesCoroutineScopeProvider.getInstance(project).coroutineScope.childScope("RecentFilesModel updates")

  private val modelState = FrontendRecentFilesMutableState(project)
  fun getRecentFiles(fileKind: RecentFileKind): List<SwitcherVirtualFile> {
    val capturedModelState = modelState.chooseStateToReadFrom(fileKind).value.entries

    return when (fileKind) {
      RecentFileKind.RECENTLY_OPENED_UNPINNED -> considerOpenedEditorWindowsForFiles(capturedModelState)
      else -> capturedModelState
    }
  }

  private fun considerOpenedEditorWindowsForFiles(filteredModel: List<SwitcherVirtualFile>): List<SwitcherVirtualFile> {
    // With the tabs disabled, switching between editor windows doesn't work anyway,
    // so trying to associate the editors with the files just produces annoying duplicate entries. 
    if (UISettings.getInstance().editorTabPlacement == UISettings.TABS_NONE) return filteredModel
    
    val editorsByFile = (FileEditorManager.getInstance(project) as? FileEditorManagerImpl)
      ?.getSelectionHistoryList().orEmpty()
      .filter { (_, editor) -> editor.isShowing }
      .groupBy(
        keySelector = { (file, _) -> file },
        valueTransform = { (_, editor) -> editor }
      )

    return filteredModel.asSequence()
      .distinct()
      .map { fileModel ->
        val editorsForSpecificFile = editorsByFile[fileModel.virtualFile]
        if (editorsForSpecificFile.isNullOrEmpty()) {
          return@map sequenceOf(fileModel)
        }
        return@map editorsForSpecificFile.asSequence().map { editor -> fileModel.withAssociatedEditorWindow(editor) }
      }.flatten()
      .toList()
  }

  fun applyFrontendChanges(filesKind: RecentFileKind, files: List<VirtualFile>, changeKind: FileChangeKind) {
    if (files.isEmpty()) return
    val filesToApply = if (changeKind == FileChangeKind.REMOVED) files
    else files.filter {
      isAllowedInRecentFilesModel(project, filesKind, it)
    }
    if (changeKind != FileChangeKind.REMOVED) {
      val filesToRemove = files - filesToApply.toSet()
      if (filesToRemove.isNotEmpty()) {
        when (filesKind) {
          RecentFileKind.RECENTLY_EDITED -> applyFrontendChanges(RecentFileKind.RECENTLY_EDITED, filesToRemove, FileChangeKind.REMOVED)
          RecentFileKind.RECENTLY_OPENED, RecentFileKind.RECENTLY_OPENED_UNPINNED -> {
            applyFrontendChanges(RecentFileKind.RECENTLY_OPENED, filesToRemove, FileChangeKind.REMOVED)
            applyFrontendChanges(RecentFileKind.RECENTLY_OPENED_UNPINNED, filesToRemove, FileChangeKind.REMOVED)
          }
        }
      }
    }
    if (filesToApply.isEmpty()) return

    LOG.trace { "Applying frontend changes for kind: $filesKind, changeKind: $changeKind, files: ${filesToApply.joinToString { it.name }}" }
    modelUpdateScope.launch {
      val frontendStateToUpdate = modelState.chooseStateToWriteTo(filesKind)
      val fileModels = filesToApply.map { convertVirtualFileToViewModel(it, project) }

      frontendStateToUpdate.update { oldList ->
        val updatedEntries = when (changeKind) {
          FileChangeKind.ADDED -> {
            val maybeItemsWithRichMetadata = oldList.entries.associateBy { it }
            val effectiveModelsToInsert = fileModels.map { fileModel -> maybeItemsWithRichMetadata[fileModel] ?: fileModel }
            effectiveModelsToInsert + (oldList.entries - effectiveModelsToInsert.toSet())
          }
          FileChangeKind.REMOVED -> {
            oldList.entries - fileModels.toSet()
          }
          FileChangeKind.UPDATED_AND_PUT_ON_TOP -> {
            fileModels + (oldList.entries - fileModels.toSet())
          }
          else -> {
            oldList.entries
          }
        }
        RecentFilesState(updatedEntries.filter { fileModel ->
          val file = fileModel.virtualFile ?: return@filter true
          isAllowedInRecentFilesModel(project, filesKind, file)
        })
      }

      when (changeKind) {
        FileChangeKind.REMOVED -> {
          FileSwitcherApi.getInstance().updateRecentFilesBackendState(createHideFilesRequest(filesKind, filesToApply, project))
        }
        else -> {
          FileSwitcherApi.getInstance().updateRecentFilesBackendState(createFilesUpdateRequest(filesKind, filesToApply, true, project))
        }
      }
    }
  }

  /**
   * Removes the files of unloading plugins from the lists of all kinds.
   * A recently opened file stays in the list after its editor closes, so no event removes the file of an unloaded plugin.
   */
  fun removeFilesOfUnloadingPlugins() {
    modelState.removeFromAllStates { fileModel -> fileModel.isFileOfUnloadingPlugin() }
  }

  suspend fun fetchInitialData(targetFilesKind: RecentFileKind, project: Project) {
    FileSwitcherApi.getInstance().updateRecentFilesBackendState(createFilesSearchRequestRequest(recentFileKind = targetFilesKind, project = project))
  }

  suspend fun subscribeToBackendRecentFilesUpdates(targetFilesKind: RecentFileKind) {
    LOG.debug("Started collecting recent files updates for kind: $targetFilesKind")
    FileSwitcherApi.getInstance()
      .getRecentFileEvents(targetFilesKind, project.projectId())
      .collect { update -> applyChangesToModel(update, targetFilesKind) }
  }

  private suspend fun applyChangesToModel(event: RecentFilesEvent, targetFilesKind: RecentFileKind) {
    when (event) {
      // An event of a file that an unload closed can come after removeFilesOfUnloadingPlugins, so the model adds no such file.
      is RecentFilesEvent.ItemsAdded -> modelState.addEvent(targetFilesKind, event.batch.map { convertDtoToModel(it) }.filterNot { it.isFileOfUnloadingPlugin() })
      is RecentFilesEvent.ItemsUpdated -> modelState.updateEvent(targetFilesKind, event.batch.map { convertDtoToModel(it) }, event.putOnTop)
      is RecentFilesEvent.ItemsRemoved -> modelState.removeEvent(targetFilesKind, event.batch.mapNotNull { convertVirtualFileIdToModel(it) })
      is RecentFilesEvent.AllItemsRemoved -> modelState.removeAllEvent(targetFilesKind)
    }
  }

  private fun SwitcherVirtualFile.isFileOfUnloadingPlugin(): Boolean = virtualFile?.let(::isFileOfUnloadingPlugin) == true

  private fun convertDtoToModel(rpcDto: SwitcherRpcDto): SwitcherVirtualFile {
    return when (rpcDto) {
      is SwitcherRpcDto.File -> SwitcherVirtualFile(rpcDto)
    }
  }

  private fun convertVirtualFileIdToModel(virtualFileId: VirtualFileId): SwitcherVirtualFile? {
    val localFile = virtualFileId.virtualFile() ?: return null
    return SwitcherVirtualFile(localFile, "deleted file", AllIcons.FileTypes.Unknown)
  }

  companion object {
    fun getInstance(project: Project): FrontendRecentFilesModel {
      return project.service<FrontendRecentFilesModel>()
    }

    suspend fun getInstanceAsync(project: Project): FrontendRecentFilesModel {
      return project.serviceAsync<FrontendRecentFilesModel>()
    }
  }
}
