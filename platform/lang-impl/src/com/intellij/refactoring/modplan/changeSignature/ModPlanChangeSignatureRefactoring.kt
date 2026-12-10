// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan.changeSignature

import com.intellij.lang.findUsages.DescriptiveNameUtil
import com.intellij.model.SymbolPointer
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.search.SearchScope
import com.intellij.refactoring.RefactoringBundle
import com.intellij.refactoring.modplan.ModPlan
import com.intellij.refactoring.modplan.ModPlanAnalysisResult
import com.intellij.refactoring.modplan.ModPlanAnalysisResult.RefusedReason
import com.intellij.refactoring.modplan.ModPlanChain
import com.intellij.refactoring.modplan.ModPlanChainBuilder
import com.intellij.refactoring.modplan.ModPlanFinalStep
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanRefactoring
import com.intellij.refactoring.modplan.ModPlanRequest
import com.intellij.util.concurrency.annotations.RequiresReadLock

/**
 * The change signature on the ModPlan engine: [chain] joins the chains of the owner of the method into the chain of one request. The
 * order is [ModPlanChangeSignatureProvider.prepareRequest], then [ModPlanChangeSignatureProvider.analyze] of the method that the
 * preparation gives, then the plan, which turns the edits into one execution.
 *
 * Unlike the safe delete, the change signature has no generic provider. A method that no provider owns is refused with
 * [RefusedReason.NOT_SUPPORTED], so the interactive change signature runs the legacy flow for it.
 *
 * The flow of the engine and its providers: [com.intellij.refactoring.modplan.changeSignature].
 */
@Service(Service.Level.APP)
class ModPlanChangeSignatureRefactoring : ModPlanRefactoring {
  override fun id(): String = REFACTORING_ID

  override fun title(): String = RefactoringBundle.message("changeSignature.refactoring.name")

  /**
   * The request has one valid subject, as [chain] checks, and a registered [ModPlanChangeSignatureProvider] that supports it owns it; it
   * searches nothing. In dumb mode, the owner is [DumbAware], as in the safe delete.
   */
  override fun isSupported(request: ModPlanRequest): Boolean {
    if (!super.isSupported(request)) return false
    val subject = request.subjects().singleOrNull() ?: return false
    val owner = findOwner(subject) ?: return false
    return DumbService.getInstance(request.project()).isUsableInCurrentContext(owner) && !owner.isLegacyOnly(subject)
  }

  /** Checks the subject, prepares it with its owner, then analyzes the method that the preparation gives. */
  override fun chain(chainBuilder: ModPlanChainBuilder): ModPlanChain<ModPlanFinalStep<ModPlan>> {
    val subjects = chainBuilder.request.subjects()
    // The change signature changes one method. A request always has a subject, so the refusal is at the first of several.
    val subject = subjects.singleOrNull() ?: return refused(chainBuilder, RefusedReason.NOT_APPLICABLE, subjects.first())
    if (subject.element() == null) return refused(chainBuilder, RefusedReason.NOT_APPLICABLE, null)
    val owner = findOwner(subject) ?: return refused(chainBuilder, RefusedReason.NOT_SUPPORTED, subject)
    if (owner.isLegacyOnly(subject)) return refused(chainBuilder, RefusedReason.NOT_SUPPORTED, subject)
    return owner.prepareRequest(chainBuilder, subject).andThen { afterPreparation, method ->
      if (method == null) return@andThen refused(afterPreparation, RefusedReason.NOT_APPLICABLE, subject)
      // The preparation may ask a question, so only the request of its builder holds the answers.
      val parameters = afterPreparation.request.optionValues().get(ModPlanChangeSignatureOptions.PARAMETERS)
      val change = ModPlanSignatureChange.parse(parameters)
                   ?: return@andThen refused(afterPreparation, RefusedReason.NOT_APPLICABLE, subject)
      val methodElement = method.element() ?: return@andThen refused(afterPreparation, RefusedReason.NOT_APPLICABLE, null)
      // The method that changes can be the base method of the subject, which can be in a library.
      if (ModPlanRefactoring.isInReadOnlyContainer(methodElement)) {
        return@andThen refused(afterPreparation, RefusedReason.NOT_APPLICABLE, method)
      }
      owner.analyze(afterPreparation, method, change).andThen { afterAnalysis, analysisStep ->
        afterAnalysis.finish { finalRequest -> planOf(finalRequest, method, analysisStep) }
      }
    }
  }

  /** Runs [analysisStep]: a refused analysis refuses the plan at the place of [method]. */
  private fun planOf(request: ModPlanRequest, method: SymbolPointer, analysisStep: ModPlanFinalStep<ModPlanAnalysisResult>): ModPlan {
    val analysis = when (val result = analysisStep.run(request)) {
      is ModPlanAnalysisResult.Refused -> return refusalOf(result.reason, method)
      is ModPlanAnalysisResult.Found -> result
    }
    val methodElement = method.element() ?: return refusalOf(RefusedReason.NOT_APPLICABLE, null)
    // As in the legacy change signature, the command names the method.
    val commandName = RefactoringBundle.message("changing.signature.of.0", DescriptiveNameUtil.getDescriptiveName(methodElement))
    // The change signature deletes no file, so the trash is not used.
    return ModPlan.createPlan(analysis.edits, analysis.conflicts, commandName, REFACTORING_ID, methodElement, trashDeletedFiles = false,
                              writeEvents = ModPlanRefactoring.WriteEvent.ofElements(listOf(methodElement)))
  }

  /** @param subject the subject that causes the refusal; null if it is gone. Its element is read now, in the read action of the chain */
  private fun refused(
    chainBuilder: ModPlanChainBuilder,
    reason: RefusedReason,
    subject: SymbolPointer?,
  ): ModPlanChain<ModPlanFinalStep<ModPlan>> {
    val refusal = refusalOf(reason, subject)
    return chainBuilder.finish { refusal }
  }

  private fun refusalOf(reason: RefusedReason, subject: SymbolPointer?): ModPlan.RefusedPlan =
    ModPlan.RefusedPlan(reason, subject?.element(), null)

  companion object {
    /** The id of the legacy change signature, `ChangeSignatureProcessorBase.REFACTORING_ID`, so the listeners hear the same id. */
    private const val REFACTORING_ID = "refactoring.changeSignature"

    @JvmStatic
    fun getInstance(): ModPlanChangeSignatureRefactoring = service()

    /**
     * Builds the request of the change of the parameter list of [method] to [change].
     *
     * @param optionValues the other options, such as [ModPlanChangeSignatureOptions.CHANGE_BASE_METHOD]. [change] replaces their
     * [ModPlanChangeSignatureOptions.PARAMETERS]
     * @param searchScope where the change signature searches the usages; null for the project
     */
    @JvmStatic
    @JvmOverloads
    @RequiresReadLock
    fun request(
      project: Project,
      method: PsiElement,
      change: ModPlanSignatureChange,
      optionValues: ModPlanOptionValues,
      searchScope: SearchScope? = null,
    ): ModPlanRequest {
      val values = optionValues.with(ModPlanChangeSignatureOptions.PARAMETERS, change.format())
      val subjects = listOf(SymbolPointer.of(method))
      if (searchScope == null) return ModPlanRequest(project, subjects, values)
      return ModPlanRequest(project, subjects, values, ModPlanRequest.searchScopeSupplier(searchScope))
    }

    /** @return the first provider in the extension order that is applicable to [subject]; null if there is none */
    private fun findOwner(subject: SymbolPointer): ModPlanChangeSignatureProvider? =
      ModPlanChangeSignatureProvider.EP_NAME.findFirstSafe { it.isApplicable(subject) }
  }
}
