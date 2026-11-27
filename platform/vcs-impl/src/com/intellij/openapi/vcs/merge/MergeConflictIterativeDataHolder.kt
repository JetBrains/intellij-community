// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.merge

import com.intellij.diff.DiffManagerEx
import com.intellij.diff.merge.IterativeResolveSupport
import com.intellij.diff.merge.LangSpecificMergeConflictResolverWrapper
import com.intellij.diff.merge.MergeConflictModel
import com.intellij.diff.merge.MergeRediffResult
import com.intellij.diff.merge.MergeRequest
import com.intellij.diff.merge.MergeRequestHandler
import com.intellij.diff.merge.TextMergeRequest
import com.intellij.diff.tools.util.base.TextDiffSettingsHolder
import com.intellij.diff.util.DiffPlaces
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.command.UndoConfirmationPolicy
import com.intellij.openapi.components.service
import com.intellij.openapi.diff.DiffBundle
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.annotations.RequiresEdt
import it.unimi.dsi.fastutil.ints.IntArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus

/**
 * The merge models of the iterative resolution, by their files. It creates the merge model of a file on the first request, keeps it,
 * and disposes it with the parent disposable. [MultipleFileMergeModel] keeps one for the Conflicts dialog, and another merge session
 * can keep its own.
 *
 * @param onModelCreated gets each new merge model and its file, for example to listen to the changes of the model.
 */
@ApiStatus.Internal
class MergeConflictIterativeDataHolder(
  private val project: Project,
  private val parentDisposable: Disposable,
  private val onModelCreated: (VirtualFile, MergeConflictModel) -> Unit = { _, _ -> },
) {
  private val mergeConflictModels = mutableMapOf<VirtualFile, MergeConflictModel>()

  @RequiresEdt
  fun getMergeConflictModel(file: VirtualFile): MergeConflictModel? = mergeConflictModels[file]

  @RequiresEdt
  fun isFileResolved(file: VirtualFile): Boolean {
    val mergeConflictModel = mergeConflictModels[file] ?: return false
    return mergeConflictModel.getAllChanges().all { change -> change.isResolved }
  }

  @RequiresEdt
  fun getResolvedFilesAndModels(): Map<VirtualFile, MergeConflictModel> {
    return mergeConflictModels.filter { it.value.getUnresolvedChanges().isEmpty() }
  }

  @RequiresEdt
  fun removeFiles(files: List<VirtualFile>) {
    val removedModels = files.mapNotNull { mergeConflictModels.remove(it) }
    runWriteAction {
      removedModels.forEach { model ->
        val affected = model.getAllChanges().mapTo(IntArrayList()) { it.index }
        model.executeMergeCommand(commandName = DiffBundle.message("merge.dialog.reset.change.command"),
                                  commandGroupId = null,
                                  undoConfirmationPolicy = UndoConfirmationPolicy.DEFAULT,
                                  bulkUpdate = true,
                                  affectedIndexes = affected) {
          model.resetAllChanges()
        }
      }
    }
    removedModels.forEach(Disposer::dispose)
  }

  /**
   * Prepares the iterative resolution model for the [file] from an already built [request]. Keeps the model of the file, and returns
   * it again for the next request.
   */
  suspend fun prepareModelIfSupported(file: VirtualFile, request: MergeRequest): MergeModelPreparation =
    withContext(Dispatchers.EDT) {
      if (request !is TextMergeRequest || !isMergeRequestSupported(request)) return@withContext MergeModelPreparation.Unsupported
      val model = mergeConflictModels.getOrPut(file) {
        val conflictResolver = LangSpecificMergeConflictResolverWrapper(project, request.contents)
        val created = MergeConflictModel(project, request, conflictResolver)
        // Register the model before the rediff, so that a cancelled rediff does not leak it
        Disposer.register(parentDisposable, created)
        val settings = service<TextDiffSettingsHolder>().getSettings(DiffPlaces.MERGE)
        when (val result = created.rediff(settings.ignorePolicy, settings.isAutoResolveImportConflicts)) {
          is MergeRediffResult.Success -> Unit
          is MergeRediffResult.Failure -> {
            Disposer.dispose(created)
            return@withContext MergeModelPreparation.Failed(result)
          }
        }
        onModelCreated(file, created)
        created
      }
      IterativeResolveSupport.setData(request, model)
      MergeModelPreparation.Prepared(model)
    }

  @RequiresEdt
  fun getAiFileSnapshot(file: VirtualFile): MergeConflictAiFileSnapshot? {
    val model = mergeConflictModels[file] ?: return null
    val changes = model.getAllChanges()
    return MergeConflictAiFileSnapshot(
      totalConflicts = changes.size,
      resolvedConflicts = changes.count { it.isResolved },
      unresolvedConflicts = changes.count { !it.isResolved },
    )
  }

  @RequiresEdt
  fun resolveAutoResolvableConflicts(file: VirtualFile): Boolean {
    val model = mergeConflictModels[file] ?: return false
    if (model.getAutoResolvableChanges().isEmpty()) return false

    runWriteAction {
      model.resolveAllChangesAutomatically()
    }
    return true
  }

  private fun isMergeRequestSupported(mergeRequest: TextMergeRequest): Boolean {
    return when (DiffManagerEx.getInstance().getHandler(project, mergeRequest)) {
      is MergeRequestHandler.BuiltInHandler -> true
      is MergeRequestHandler.UserConfiguredExternalToolHandler, is MergeRequestHandler.ExtensionBasedHandler -> false
    }
  }
}

/**
 * The result of [MergeConflictIterativeDataHolder.prepareModelIfSupported].
 */
@ApiStatus.Internal
sealed interface MergeModelPreparation {
  /** The iterative resolution supports the file, and [model] holds its changes. */
  data class Prepared(val model: MergeConflictModel) : MergeModelPreparation

  /** An external tool or a non-text request handles the file. */
  data object Unsupported : MergeModelPreparation

  /** The rediff of the merge model stopped with the [failure], so the file has no merge model. */
  data class Failed(val failure: MergeRediffResult.Failure) : MergeModelPreparation
}

@ApiStatus.Internal
data class MergeConflictAiFileSnapshot(
  @JvmField val totalConflicts: Int,
  @JvmField val resolvedConflicts: Int,
  @JvmField val unresolvedConflicts: Int,
)