// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.refactoring.BaseRefactoringProcessor
import com.intellij.refactoring.RefactoringBundle
import com.intellij.refactoring.introduceParameter.IntroduceParameterProcessor
import com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterFlow
import com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions
import com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterRefactoring
import com.intellij.refactoring.modplan.ModPlan
import com.intellij.refactoring.modplan.ModPlanAnalysisResult
import com.intellij.refactoring.modplan.ModPlanConflictKind
import com.intellij.refactoring.modplan.ModPlanExecutionResult
import com.intellij.refactoring.modplan.ModPlanExecutor
import com.intellij.refactoring.modplan.ModPlanRequest
import com.intellij.refactoring.util.CommonRefactoringUtil
import com.intellij.model.SymbolPointer
import org.jetbrains.annotations.TestOnly

/** Runs the tests of the legacy Introduce Parameter on the ModPlan engine. */
@TestOnly
object ModPlanIntroduceParameterTestSupport {
  /**
   * Introduces the parameter that [processor] is built for on the ModPlan engine, as the legacy processor does in a unit test: a conflict
   * throws [BaseRefactoringProcessor.ConflictsInTestsException], unless the test ignores the conflicts, and then the change is written. A
   * refusal with a message of a language throws [CommonRefactoringUtil.RefactoringErrorHintException], as the legacy processor does; another
   * refusal throws an [AssertionError]: the legacy refactoring has no such refusal. The plan is made on a background thread, as the MCP
   * tool makes it.
   *
   * The engine takes the options that the processor was built with. A test that converts the anonymous class itself gives the lambda to
   * the processor as its initializer.
   *
   * @param replaceDuplicates whether the duplicates of the method in its file are replaced too, in the same plan, as the processor of the
   * test decides in its override of `isReplaceDuplicates`
   */
  @JvmStatic
  fun introduceParameterOnModPlan(processor: IntroduceParameterProcessor, replaceDuplicates: Boolean) {
    introduceParameterOnModPlan(runReadActionBlocking { createRequest(processor, replaceDuplicates) })
  }

  /** As above, for a [request] that the test builds itself. */
  @JvmStatic
  fun introduceParameterOnModPlan(request: ModPlanRequest) {
    val plan: ModPlan = PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread<ModPlan> {
      runReadActionBlocking { ModPlanIntroduceParameterRefactoring().plan(request) }
    })
    when (plan) {
      is ModPlan.RefusedPlan -> {
        // The refusal of a language, which the legacy processor shows as an error hint too.
        val message = plan.message
        if (plan.reason == ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE && message != null) {
          throw CommonRefactoringUtil.RefactoringErrorHintException(RefactoringBundle.getCannotRefactorMessage(message))
        }
        throw AssertionError("refused: ${plan.reason} ${message.orEmpty()}")
      }
      is ModPlan.AcceptedPlan -> {
        if (plan.conflicts.needsConfirmation() && !BaseRefactoringProcessor.ConflictsInTestsException.isTestIgnore()) {
          throw BaseRefactoringProcessor.ConflictsInTestsException(
            plan.conflicts.conflicts
              .filter { it.kind != ModPlanConflictKind.NON_CODE_USAGE && it.kind != ModPlanConflictKind.CHANGED_NON_CODE_USAGE }
              .flatMap { it.messages })
        }
        val result = ModPlanExecutor.execute(plan.execution, true, plan.writeEvents)
        if (result !is ModPlanExecutionResult.Applied) throw AssertionError("not applied: $result")
      }
    }
  }

  private fun createRequest(processor: IntroduceParameterProcessor, replaceDuplicates: Boolean): ModPlanRequest {
    val expression = processor.expressionToSearch
    val localVariable = processor.localVariable
    val initializer = processor.parameterInitializer?.expression
    // A legacy test converts the anonymous class itself and gives the lambda, which is not in a file, as the initializer.
    val convertedToLambda = initializer != null && !initializer.isPhysical
    val values = ModPlanIntroduceParameterFlow.findLocations(expression, localVariable)
      ?: throw AssertionError("Not on the engine: the expression is in no file and has not the data of its place")
    val answers = values
      .with(ModPlanIntroduceParameterOptions.ENCLOSING_METHOD, ModPlanIntroduceParameterOptions.locationOf(processor.methodToSearchFor))
      .with(ModPlanIntroduceParameterOptions.PARAMETER_NAME, processor.parameterName)
      .with(ModPlanIntroduceParameterOptions.PARAMETER_TYPE, processor.forcedType.getCanonicalText(true))
      .with(ModPlanIntroduceParameterOptions.REPLACE_OCCURRENCES, ModPlanIntroduceParameterOptions.formatReplaceChoice(processor.replaceOccurrencesChoice))
      .with(ModPlanIntroduceParameterOptions.DECLARE_FINAL, processor.isDeclareFinal)
      .with(ModPlanIntroduceParameterOptions.GENERATE_DELEGATE, processor.isGenerateDelegate)
      .with(ModPlanIntroduceParameterOptions.CONVERT_TO_LAMBDA, processor.isReplaceWithLambda || convertedToLambda)
      .with(ModPlanIntroduceParameterOptions.DELETE_LOCAL_VARIABLE, processor.isRemoveLocalVariable)
      .with(ModPlanIntroduceParameterOptions.USE_INITIALIZER, localVariable != null && expression == null)
      .with(ModPlanIntroduceParameterOptions.REPLACE_FIELDS_WITH_GETTERS,
            ModPlanIntroduceParameterOptions.ReplaceFieldsWithGetters.ofLegacyValue(processor.replaceFieldsWithGetters))
      .with(ModPlanIntroduceParameterOptions.PARAMETERS_TO_REMOVE,
            ModPlanIntroduceParameterOptions.formatParametersToRemove(processor.parameterListToRemove))
      .with(ModPlanIntroduceParameterOptions.DUPLICATES, if (replaceDuplicates) ModPlanIntroduceParameterOptions.ALL_DUPLICATES else "")
    return ModPlanRequest(processor.project, listOf(SymbolPointer.of(processor.methodToSearchFor)), answers)
  }
}
