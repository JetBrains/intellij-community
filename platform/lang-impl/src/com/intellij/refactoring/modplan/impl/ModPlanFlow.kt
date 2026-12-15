// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan.impl

import com.intellij.find.findUsages.PsiElement2UsageTargetAdapter
import com.intellij.ide.DataManager
import com.intellij.navigation.NavigationItem
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.project.DumbModeBlockedFunctionality
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.GeneratedSourcesFilter
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.vfs.ReadonlyStatusHandler
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.findElement
import com.intellij.refactoring.RefactoringBundle
import com.intellij.refactoring.RefactoringUsageCollector
import com.intellij.refactoring.listeners.RefactoringEventData
import com.intellij.refactoring.listeners.RefactoringEventListener
import com.intellij.refactoring.modplan.ModPlan
import com.intellij.refactoring.modplan.ModPlanAnalysisResult
import com.intellij.refactoring.modplan.ModPlanChain
import com.intellij.refactoring.modplan.ModPlanConflictKind
import com.intellij.refactoring.modplan.ModPlanExecutionResult
import com.intellij.refactoring.modplan.ModPlanExecutor
import com.intellij.refactoring.modplan.ModPlanFinalStep
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanRefactoring
import com.intellij.refactoring.modplan.ModPlanRequest
import com.intellij.refactoring.modplan.ModPlanUiInterpreter
import com.intellij.refactoring.util.CommonRefactoringUtil
import com.intellij.usageView.UsageInfo
import com.intellij.usages.UsageTarget
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.intellij.util.containers.MultiMap
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.VisibleForTesting
import kotlin.time.measureTimedValue

/**
 * The interactive flow of [refactoring] on the ModPlan engine, in the steps of the legacy flow: the questions, the search for usages, the
 * conflicts and the write. Its UI is [ModPlanFlowUi], and the questions are the steps of the chain of the refactoring, which
 * [ModPlanUiInterpreter] asks, see [run]. A subclass changes a step for its refactoring with a protected hook, such as [previewTargets].
 *
 * The questions and the search for usages run in a background read action under a modal progress that the user can cancel, as in the
 * legacy flow, and a write action restarts them. Everything that PSI gives to the EDT is read there, so the EDT only shows and writes: the
 * write runs on the EDT, with no progress, in one command; its undo step is global unless the refactoring was started in an editor.
 *
 * Non-code usages in comments, strings and non-code files do not block the refactoring. They are listed in the conflicts that the user
 * confirms. With no conflicts, they are shown in a preview where the user chooses to go on. The legacy safe delete shows them in the same
 * way.
 *
 * If the request answers [ModPlanRefactoring.PREVIEW], as the Preview button of a legacy dialog does, the preview shows the usages of the
 * plan as well, and the user may exclude some: the final step of the chain plans again without them, with no new question, and the
 * refactoring leaves them as they are. A plan that changes usages in comments, strings, non-code files or generated code shows this
 * preview also without the answer, as the legacy rename does. If the user cancels the conflicts after the chain asked its questions, the
 * questions are asked again, as the legacy dialog stays open under the conflicts.
 *
 * In dumb mode, as in the legacy flow: a refactoring whose owner of a subject is not dumb aware is not supported, so the legacy flow runs
 * and decides; an index that is not ready in a step of the run tells the user that the refactoring waits for the indexing, see
 * [Result.FAILED].
 *
 * A refusal [ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED] can also come after the questions. The cause is an element that a question
 * adds, or a usage that the engine cannot edit. Then the flow returns [Result.LEGACY], and the legacy flow asks its questions and searches
 * the usages again.
 */
@ApiStatus.Internal
open class ModPlanFlow(protected val refactoring: ModPlanRefactoring) {
  enum class Result {
    /** The legacy flow has to run, also after the questions, see the KDoc of [ModPlanFlow]. */
    LEGACY,

    /** The refactoring was written. */
    DONE,

    /** Nothing was written: the user cancelled. */
    CANCELLED,

    /** Nothing was written yet: a preview is shown, and the user goes on from it later. */
    PREVIEW_SHOWN,

    /** The refactoring was refused or failed, and the user was told. */
    FAILED,
  }

  /**
   * The targets of the preview and the text of their node.
   *
   * @property elements the targets; an element that is not a navigation item is shown by its navigation element
   */
  class PreviewTargets(val elements: List<PsiElement>, val nodeText: @Nls String)

  /**
   * Runs [refactoring] for [request] if the flow handles it.
   *
   * @param interactive whether the user is asked: the questions of the chain, each where the chain needs its answer. Otherwise the options
   * of the request answer every question
   * @param onApplied runs after the write, on the EDT
   */
  @RequiresEdt
  fun run(request: ModPlanRequest, interactive: Boolean, onApplied: () -> Unit): Result {
    val project = request.project()
    return runOrNotifyDumbMode(project, Result.FAILED) {
      val ui = ModPlanFlowUi.getInstance()
      // An element in a jar, a binary or a compiled file is not supported, so what is left to check before the questions is that the
      // files of the targets can be written.
      val askedFiles = runReadActionBlocking {
        if (refactoring.isSupported(request)) targetsOf(request)?.let { filesOf(it) } else null
      } ?: return@runOrNotifyDumbMode Result.LEGACY
      if (!ReadonlyStatusHandler.ensureFilesWritable(project, *askedFiles.toTypedArray())) return@runOrNotifyDumbMode Result.CANCELLED

      val run = FlowRun(request, interactive, ui, askedFiles, onApplied)
      val planned = run.plan(request) ?: return@runOrNotifyDumbMode Result.CANCELLED
      run.proceed(planned, confirm = true)
    }
  }

  /**
   * Shows the refusal of the plan with its [message]. By default "Cannot perform refactoring." and [message], see [ModPlanFlowUi.showError];
   * a refactoring whose legacy flow words the error differently shows the legacy text.
   */
  @RequiresEdt
  protected open fun showRefusal(ui: ModPlanFlowUi, project: Project, message: @NlsContexts.DialogMessage String?) {
    ui.showError(project, refactoring, message)
  }

  /** The targets of the preview of [plan]. By default, the subjects of [request] with [ModPlanRefactoring.targetsNodeText]. */
  @RequiresReadLock
  protected open fun previewTargets(plan: ModPlan.AcceptedPlan, request: ModPlanRequest): PreviewTargets =
    PreviewTargets(targetsOf(request).orEmpty(), refactoring.targetsNodeText())

  /**
   * The plan, and everything of it that the EDT shows, read in the read action that made the plan. It holds no [PsiElement]: the elements
   * are behind smart pointers, as the EDT reads them after the read action.
   */
  private sealed interface Planned {
    class Refused(val refusedPlan: ModPlan.RefusedPlan) : Planned

    /**
     * @property targets the targets of the preview, see [previewTargets]
     * @property targetsNodeText the text of the node of [targets]
     * @property conflicts the messages of the conflicts by the element they are about, if the user has to confirm them
     * @property nonCodeUsages the non-code usages of the preview
     * @property files the files that must be writable for the plan, see
     * [com.intellij.refactoring.modplan.ModPlanExecution.writtenFilesAndDirectories]
     */
    class Ready(
      val plan: ModPlan.AcceptedPlan,
      val targets: Array<out UsageTarget>,
      val targetsNodeText: @Nls String,
      val conflicts: MultiMap<SmartPsiElementPointer<PsiElement>, String>?,
      val nonCodeUsages: Array<UsageInfo>,
      val files: List<VirtualFile>,
    ) : Planned
  }

  /** @return [plan] and everything of it that the EDT shows */
  @RequiresReadLock
  private fun planned(plan: ModPlan, request: ModPlanRequest): Planned {
    val acceptedPlan = when (plan) {
      is ModPlan.RefusedPlan -> return Planned.Refused(plan)
      is ModPlan.AcceptedPlan -> plan
    }
    val conflicts = if (acceptedPlan.conflicts.needsConfirmation()) {
      conflictsOf(targetsOf(request)?.firstOrNull(), acceptedPlan)
    }
    else {
      null
    }
    val files = acceptedPlan.execution.writtenFilesAndDirectories
    val previewTargets = previewTargets(acceptedPlan, request)
    // A target can be a wrapper that is not a navigation item, such as a Kotlin function with its base functions.
    val usageTargets = previewTargets.elements.mapNotNull { target ->
      (if (target is NavigationItem) target else target.navigationElement).takeIf { it is NavigationItem }
    }
    return Planned.Ready(acceptedPlan, PsiElement2UsageTargetAdapter.convert(usageTargets.toTypedArray(), true), previewTargets.nodeText,
                         conflicts, nonCodeUsages(acceptedPlan), files)
  }

  /**
   * One run of [refactoring] for [request] in the flow, from the questions to the write.
   *
   * @property askedFiles the files that the user already made writable, which are not asked again
   */
  private inner class FlowRun(
    val request: ModPlanRequest,
    val interactive: Boolean,
    val ui: ModPlanFlowUi,
    val askedFiles: Set<VirtualFile>,
    val onApplied: () -> Unit,
  ) {
    val project: Project = request.project()

    /**
     * Runs the chain of the refactoring from [answeredRequest], the request of the caller or the one with the answers of an earlier run of
     * the chain: what it answers is not asked again.
     *
     * @return the plan with the answers, and everything of it that the EDT shows; null if the user cancelled
     */
    @RequiresEdt
    fun plan(answeredRequest: ModPlanRequest): PlannedRun? {
      val title = refactoring.title()
      val answers: ModPlanOptionValues
      val finalStep: ModPlanFinalStep<ModPlan>
      val searchRequest: ModPlanRequest
      if (interactive) {
        val finished = ModPlanUiInterpreter.getInstance().interpret(title, answeredRequest, refactoring::chain) ?: return null
        answers = finished.answers
        finalStep = finished.value
        searchRequest = ModPlanChain.withOptionValues(request, finished.answers)
      }
      else {
        answers = answeredRequest.optionValues()
        finalStep = ModPlanFinalStep { refactoring.plan(it) }
        searchRequest = answeredRequest
      }
      // The step of the plan runs here, after every question: the search and the edits that the user waits for.
      val (planned, searchDuration) = measureTimedValue { inBackground(project, title) { planned(finalStep.run(searchRequest), request) } }
      RefactoringUsageCollector.USAGES_SEARCHED.log(refactoring.javaClass, planned == null, searchDuration.inWholeMilliseconds)
      return PlannedRun(planned ?: return null, answers, finalStep)
    }

    /**
     * The steps after the questions: the conflicts, the preview, and the write of the plan.
     *
     * @param confirm whether the user confirms the plan before the write: in the conflicts, and in a preview. The preview is
     * [previewUsages] if the answers ask for it with [ModPlanRefactoring.PREVIEW] or if the plan changes usages in comments, strings,
     * non-code files or generated code, as the legacy rename does; else [previewNonCodeUsages]. False when the user goes on from a
     * preview: the legacy flow shows the conflicts once, before the preview.
     */
    @RequiresEdt
    fun proceed(plannedRun: PlannedRun, confirm: Boolean): Result {
      val readyOutcome = when (val plannedOutcome = plannedRun.planned) {
        is Planned.Refused -> {
          if (plannedOutcome.refusedPlan.reason == ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED) return Result.LEGACY
          // An element that the questions added, such as a base method of a library, is refused with the message of the legacy flow.
          val element = plannedOutcome.refusedPlan.location?.let { location -> runReadActionBlocking { location.findElement() } }
          if (element == null || CommonRefactoringUtil.checkReadOnlyStatus(project, element)) {
            showRefusal(ui, project, plannedOutcome.refusedPlan.message)
          }
          return Result.FAILED
        }
        is Planned.Ready -> plannedOutcome
      }
      if (confirm && readyOutcome.conflicts != null) {
        // The conflicts dialog takes the elements themselves, so they are read from the pointers right before it.
        val conflicts = runReadActionBlocking { elementsOf(readyOutcome.conflicts, request) }
        val data = RefactoringEventData()
        data.putUserData(RefactoringEventData.CONFLICTS_KEY, conflicts.values())
        project.messageBus.syncPublisher(RefactoringEventListener.REFACTORING_EVENT_TOPIC).conflictsDetected(refactoring.id(), data)
        if (!ui.confirmConflicts(project, conflicts)) {
          // The questions stand for the legacy dialog, which stays open under its conflicts: the user goes back to them.
          if (plannedRun.answers == request.optionValues()) return Result.CANCELLED
          return plan(request)?.let { proceed(it, confirm = true) } ?: Result.CANCELLED
        }
      }
      if (confirm) {
        val shown = if (plannedRun.answers.get(ModPlanRefactoring.PREVIEW) || changesNonRegularUsages(readyOutcome.plan)) {
          previewUsages(plannedRun, readyOutcome)
        }
        else {
          previewNonCodeUsages(plannedRun, readyOutcome)
        }
        if (shown) return Result.PREVIEW_SHOWN
      }
      val files = readyOutcome.files.filter { it !in askedFiles }
      if (files.isNotEmpty() && !ReadonlyStatusHandler.ensureFilesWritable(project, *files.toTypedArray())) return Result.CANCELLED
      // A file that changed since the plan makes the execution stale, and then nothing is written, as for a file that cannot be written.
      val (executionResult, executeDuration) = measureTimedValue {
        ModPlanExecutor.execute(readyOutcome.plan.execution, isGlobalUndo(), readyOutcome.plan.writeEvents)
      }
      RefactoringUsageCollector.EXECUTED.log(refactoring.javaClass, executeDuration.inWholeMilliseconds)
      return when (executionResult) {
        is ModPlanExecutionResult.Applied -> {
          onApplied()
          Result.DONE
        }
        is ModPlanExecutionResult.Stale, is ModPlanExecutionResult.ReadOnly, is ModPlanExecutionResult.Failed -> {
          ui.showError(project, refactoring, null)
          Result.FAILED
        }
      }
    }

    /**
     * The preview that the flow shows by itself, as the legacy safe delete does: the non-code usages that the refactoring leaves as they
     * are. It is not shown after conflicts: the conflicts dialog already listed them. The user excludes nothing, as nothing of it is
     * written: the user goes on with the plan, or plans again.
     *
     * @return true if the preview is shown; the user's choice comes later
     */
    @RequiresEdt
    private fun previewNonCodeUsages(plannedRun: PlannedRun, readyOutcome: Planned.Ready): Boolean {
      if (readyOutcome.conflicts != null) return false
      val commandName = readyOutcome.plan.execution.commandName
      return ui.previewNonCodeUsages(project, refactoring, commandName, readyOutcome.targets, readyOutcome.targetsNodeText,
                                     readyOutcome.nonCodeUsages) { previewAgain ->
        runOrNotifyDumbMode(project, Unit) {
          if (previewAgain) {
            planAgain(plannedRun.answers)
          }
          else {
            proceed(plannedRun, confirm = false)
          }
        }
      }
    }

    /**
     * The preview that the user asked for with [ModPlanRefactoring.PREVIEW], as the Preview button of a legacy dialog: the usages that the
     * plan changes, and the non-code usages. It is shown also after conflicts, as in the legacy flow. The user may exclude usages: then the
     * final step plans again without them, see [ModPlanRefactoring.EXCLUDED_USAGES], and that plan is written with no conflicts and no
     * preview; else the shown plan is written.
     *
     * @return true if the preview is shown; the user's choice comes later
     */
    @RequiresEdt
    private fun previewUsages(plannedRun: PlannedRun, readyOutcome: Planned.Ready): Boolean {
      return ui.previewUsages(project, refactoring, readyOutcome.targets, readyOutcome.targetsNodeText, readyOutcome.plan,
                              readyOutcome.nonCodeUsages) { previewAgain, excludedUsages ->
        runOrNotifyDumbMode(project, Unit) {
          when {
            previewAgain -> planAgain(plannedRun.answers)
            excludedUsages.isEmpty() -> proceed(plannedRun, confirm = false)
            else -> {
              // The shown plan is stale after a change of its files, as for the write of it: the excluded places moved.
              if (runReadActionBlocking { ModPlanExecutor.staleFiles(readyOutcome.plan.execution) }.isNotEmpty()) {
                ui.showError(project, refactoring, null)
                return@runOrNotifyDumbMode
              }
              val excluded = runReadActionBlocking { ModPlanRefactoring.excludedUsagesOf(excludedUsages) }
              val requestWithoutExcluded =
                ModPlanChain.withOptionValues(request, plannedRun.answers.with(ModPlanRefactoring.EXCLUDED_USAGES, excluded))
              inBackground(project, refactoring.title()) { planned(plannedRun.finalStep.run(requestWithoutExcluded), request) }
                ?.let { proceed(PlannedRun(it, plannedRun.answers, plannedRun.finalStep), confirm = false) }
            }
          }
        }
      }
    }

    /** Whether [acceptedPlan] changes usages in comments, strings, non-code files or generated code. */
    @RequiresEdt
    private fun changesNonRegularUsages(acceptedPlan: ModPlan.AcceptedPlan): Boolean {
      if (acceptedPlan.conflicts.changedNonCodeUsages().isNotEmpty()) return true
      return runReadActionBlocking {
        acceptedPlan.usages.any { usage -> usage.virtualFile?.let { GeneratedSourcesFilter.isGeneratedSourceByAnyFilter(it, project) } == true }
      }
    }

    /** Runs the chain again with [answers] and shows the preview of its plan, for the rerun of a preview. */
    @RequiresEdt
    private fun planAgain(answers: ModPlanOptionValues) {
      plan(ModPlanChain.withOptionValues(request, answers))?.let { proceed(it, confirm = true) }
    }
  }

  /**
   * The plan of a run as the EDT shows it, and the answers of the run.
   *
   * @property finalStep plans again for a request with the answers, see [ModPlanRefactoring.EXCLUDED_USAGES]
   */
  private class PlannedRun(val planned: Planned, val answers: ModPlanOptionValues, val finalStep: ModPlanFinalStep<ModPlan>)

  companion object {
    /** The non-code usages of [acceptedPlan] as the usages of the usage view. */
    @VisibleForTesting
    @JvmStatic
    @RequiresReadLock
    fun nonCodeUsages(acceptedPlan: ModPlan.AcceptedPlan): Array<UsageInfo> =
      acceptedPlan.conflicts.nonCodeUsages().mapNotNull { nonCodeUsage ->
        val location = nonCodeUsage.location ?: return@mapNotNull null
        val file = location.element ?: return@mapNotNull null
        val range = location.range ?: return@mapNotNull null
        if (range.startOffset == 0 && range.endOffset == file.textLength) {
          UsageInfo(file, true)
        }
        else {
          UsageInfo(file, range.startOffset, range.endOffset, true)
        }
      }.toTypedArray()
  }

  /** The messages of the conflicts by the element they are about, or [firstTarget] if the conflict has no place. */
  @RequiresReadLock
  private fun conflictsOf(
    firstTarget: PsiElement?,
    acceptedPlan: ModPlan.AcceptedPlan,
  ): MultiMap<SmartPsiElementPointer<PsiElement>, String> {
    val messages = MultiMap<SmartPsiElementPointer<PsiElement>, String>()
    for (conflict in acceptedPlan.conflicts.conflicts) {
      if (conflict.kind == ModPlanConflictKind.CHANGED_NON_CODE_USAGE) continue
      val element = conflict.location?.findElement() ?: firstTarget ?: continue
      messages.putValues(SmartPointerManager.createPointer(element), conflict.messages)
    }
    return messages
  }

  /** The messages of [conflicts] by the live element; a conflict whose element is gone goes to the first target. */
  @RequiresReadLock
  private fun elementsOf(conflicts: MultiMap<SmartPsiElementPointer<PsiElement>, String>, request: ModPlanRequest): MultiMap<PsiElement, String> {
    val firstTarget = targetsOf(request)?.firstOrNull()
    val messages = MultiMap<PsiElement, String>()
    for ((pointer, values) in conflicts.entrySet()) {
      val element = pointer.element ?: firstTarget ?: continue
      messages.putValues(element, values)
    }
    return messages
  }

  /** @return the elements of the subjects of [request]; null if any of them is gone */
  @RequiresReadLock
  private fun targetsOf(request: ModPlanRequest): List<PsiElement>? = request.subjects().map { it.element() ?: return null }

  /**
   * The files of the subjects [elements] that must be writable before the questions: by default, the ones that
   * [CommonRefactoringUtil.checkReadOnlyStatusRecursively] makes writable.
   */
  @RequiresReadLock
  protected open fun filesOf(elements: Collection<PsiElement>): Set<VirtualFile> {
    val files = LinkedHashSet<VirtualFile>()
    for (element in elements) {
      if (element is PsiDirectory) {
        CommonRefactoringUtil.collectReadOnlyFiles(element.virtualFile, files)
      }
      else {
        element.containingFile?.virtualFile?.let { files.add(it) }
      }
    }
    return files
  }

  /** As in the legacy flow: an undo step of an action started in an editor is local to it, and needs no confirmation. */
  @Suppress("DEPRECATION")
  private fun isGlobalUndo(): Boolean = CommonDataKeys.EDITOR.getData(DataManager.getInstance().dataContext) == null
}

/**
 * Runs [action]. If an index that it reads is not ready, as in dumb mode, the user is told that the refactoring is not available while
 * the IDE indexes, as `BaseRefactoringProcessor.doRun` tells, and [onIndexNotReady] is returned.
 */
private fun <T> runOrNotifyDumbMode(project: Project, onIndexNotReady: T, action: () -> T): T {
  return try {
    action()
  }
  catch (_: IndexNotReadyException) {
    val message = RefactoringBundle.message("refactoring.dumb.mode.notification")
    DumbService.getInstance(project).showDumbModeNotificationForFunctionality(message, DumbModeBlockedFunctionality.Refactoring)
    onIndexNotReady
  }
}
