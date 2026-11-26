// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.merge

import com.intellij.diff.DiffManager
import com.intellij.diff.merge.MergeResult
import com.intellij.diff.statistics.FileOpenedFrom
import com.intellij.diff.statistics.FileOpenedHow
import com.intellij.diff.statistics.FileOpenedOn
import com.intellij.diff.statistics.MergeFlow
import com.intellij.diff.statistics.MergeStatisticsCollector
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.VcsBundle
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.util.concurrency.annotations.RequiresBlockingContext
import com.intellij.util.concurrency.annotations.RequiresEdt

/**
 * Opens a file of [MultipleFileMergeDialog] in the three-side merge viewer, and gives the result of the viewer to the [model].
 */
internal class MergeViewerLauncher(private val project: Project, private val model: MultipleFileMergeModel) {
  /** How many times each file has been opened in the three-side viewer (1 on the first open). */
  private val fileOpenCounts = mutableMapOf<VirtualFile, Int>()

  /**
   * Returns the result of the viewer. The viewer must be modal, because it must report its result before it returns.
   */
  @RequiresBlockingContext
  @RequiresEdt
  fun showMergeViewer(file: VirtualFile, from: FileOpenedFrom, howOpened: FileOpenedHow, modalTaskOwner: ModalTaskOwner): MergeResult {
    var mergeResult: MergeResult? = null
    val request = runWithModalProgressBlocking(modalTaskOwner,
                                               VcsBundle.message("multiple.file.merge.dialog.progress.title.loading.revisions")) {
      model.mergeRequestBuilder(file).withTitles().withCallback { result: MergeResult ->
        mergeResult = result
        val resolution = model.applyViewerResult(file, result)
        if (resolution != null) {
          runWithModalProgressBlocking(modalTaskOwner,
                                       VcsBundle.message("multiple.file.merge.dialog.progress.title.resolving.conflicts")) {
            model.markFilesProcessed(listOf(file), resolution)
          }
        }
      }.build()
        .getOrThrow()
        .also { request -> model.dataHolder.prepareModelIfSupported(file, request) }
    }

    val times = fileOpenCounts.getOrDefault(file, 0) + 1
    fileOpenCounts[file] = times
    val usedOn = if (model.dataHolder.isFileResolved(file)) FileOpenedOn.RESOLVED else FileOpenedOn.UNRESOLVED
    MergeStatisticsCollector.logFileOpened(project, times, from, usedOn, howOpened)

    // Tag the request so the three-side merge viewer reports the same flow for its own events (side.applied / revert.used in the viewer).
    request.putUserData(MergeStatisticsCollector.MERGE_FLOW_KEY, MergeFlow.ITERATIVE)
    DiffManager.getInstance().showMerge(project, request)
    return mergeResult!!
  }
}
