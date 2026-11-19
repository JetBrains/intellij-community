// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.devkit.compose.inspections

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.Key
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.CachedValue
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleSets

abstract class ComposeSwingInspection : LocalInspectionTool() {
  private val ruleId = javaClass.simpleName.removeSuffix("Inspection").removePrefix("ComposeSwing")
  private val ruleSet = ComposeSwingRuleSets.ruleSets.entries.single { [_, rules] -> rules.any { it.id == ruleId } }.key

  @Suppress("HardCodedStringLiteral")
  override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
    val module = ModuleUtilCore.findModuleForPsiElement(holder.file) ?: return PsiElementVisitor.EMPTY_VISITOR
    val (swingModifier, composable) = availableAnchors(module)
    val hasRequiredAnchor = when (ruleSet) {
      "compose-runtime", "compose-swing-animation" -> swingModifier && composable
      "compose-swing-foundation" -> swingModifier && (ruleId !in foundationComposableRules || composable)
      "compose-swing-components" -> swingModifier && (ruleId !in componentComposableRules || composable)
      "compose-swing-core" -> swingModifier && (ruleId !in coreComposableRules || composable)
      else -> false
    }
    if (!hasRequiredAnchor) {
      return PsiElementVisitor.EMPTY_VISITOR
    }
    val rule = ComposeSwingRuleSets.ruleSets.getValue(ruleSet).single { it.id == ruleId }
    return rule.createVisitor({ element, message -> holder.registerProblem(element, message) }, InspectionRuleConfig(ruleId))
  }
}

class ComposeSwingAutoboxingStateValuePropertyInspection : ComposeSwingInspection()
class ComposeSwingBlockingCallInCompositionInspection : ComposeSwingInspection()
class ComposeSwingComponentBoundCallInDrawScopeInspection : ComposeSwingInspection()
class ComposeSwingComposableAnnotationNamingInspection : ComposeSwingInspection()
class ComposeSwingComposableLambdaParameterNamingInspection : ComposeSwingInspection()
class ComposeSwingComposableLambdaParameterPositionInspection : ComposeSwingInspection()
class ComposeSwingComposableNamingInspection : ComposeSwingInspection()
class ComposeSwingComposableNestingDepthInspection : ComposeSwingInspection()
class ComposeSwingComposableParamOrderInspection : ComposeSwingInspection()
class ComposeSwingComposableSwingModifierFactoryInspection : ComposeSwingInspection()
class ComposeSwingCompositionLocalAllowlistInspection : ComposeSwingInspection()
class ComposeSwingCompositionLocalNamingInspection : ComposeSwingInspection()
class ComposeSwingComputedStateNeverEqualPolicyInspection : ComposeSwingInspection()
class ComposeSwingComputedStateWriteInspection : ComposeSwingInspection()
class ComposeSwingConditionHoistInspection : ComposeSwingInspection()
class ComposeSwingContentEmitterReturningValuesInspection : ComposeSwingInspection()
class ComposeSwingContentLambdaTakesModifierInspection : ComposeSwingInspection()
class ComposeSwingContentSlotReusedInspection : ComposeSwingInspection()
class ComposeSwingContentTrailingLambdaInspection : ComposeSwingInspection()
class ComposeSwingCoroutineCreationDuringCompositionInspection : ComposeSwingInspection()
class ComposeSwingDefaultsVisibilityInspection : ComposeSwingInspection()
class ComposeSwingDirectSchedulingInSwingNodeInspection : ComposeSwingInspection()
class ComposeSwingFlowOperatorInvokedInCompositionInspection : ComposeSwingInspection()
class ComposeSwingFrequentlyChangingValueInspection : ComposeSwingInspection()
class ComposeSwingInvalidReadOnlyComposableInspection : ComposeSwingInspection()
class ComposeSwingLambdaParameterEventTrailingInspection : ComposeSwingInspection()
class ComposeSwingLambdaParameterInRestartableEffectInspection : ComposeSwingInspection()
class ComposeSwingListenerAddedInCompositionInspection : ComposeSwingInspection()
class ComposeSwingMirrorStateBypassedInspection : ComposeSwingInspection()
class ComposeSwingMissingNonRestartableComposableInspection : ComposeSwingInspection()
class ComposeSwingMissingReadOnlyComposableInspection : ComposeSwingInspection()
class ComposeSwingModifierComposedInspection : ComposeSwingInspection()
class ComposeSwingModifierMissingInspection : ComposeSwingInspection()
class ComposeSwingModifierNamingInspection : ComposeSwingInspection()
class ComposeSwingModifierNodeInspectablePropertiesInspection : ComposeSwingInspection()
class ComposeSwingModifierNotUsedAtRootInspection : ComposeSwingInspection()
class ComposeSwingModifierReusedInspection : ComposeSwingInspection()
class ComposeSwingModifierShouldBeForwardedToEveryBranchInspection : ComposeSwingInspection()
class ComposeSwingMultipleEmittersInspection : ComposeSwingInspection()
class ComposeSwingMultipleSwingModifierParametersInspection : ComposeSwingInspection()
class ComposeSwingMutableCollectionMutableStateInspection : ComposeSwingInspection()
class ComposeSwingMutableParamsInspection : ComposeSwingInspection()
class ComposeSwingMutableStateAutoboxingInspection : ComposeSwingInspection()
class ComposeSwingMutableStateParamInspection : ComposeSwingInspection()
class ComposeSwingOpaqueUnitKeyInspection : ComposeSwingInspection()
class ComposeSwingParameterNamingInspection : ComposeSwingInspection()
class ComposeSwingPreferCanvasDrawingInspection : ComposeSwingInspection()
class ComposeSwingPreferComposableCellsInspection : ComposeSwingInspection()
class ComposeSwingPreferFoundationLayoutInspection : ComposeSwingInspection()
class ComposeSwingPreviewAnnotationNamingInspection : ComposeSwingInspection()
class ComposeSwingPreviewNamingInspection : ComposeSwingInspection()
class ComposeSwingPreviewPublicInspection : ComposeSwingInspection()
class ComposeSwingPreviewSignatureInspection : ComposeSwingInspection()
class ComposeSwingProduceStateDoesNotAssignValueInspection : ComposeSwingInspection()
class ComposeSwingRememberContentMissingInspection : ComposeSwingInspection()
class ComposeSwingRememberInCompositionInspection : ComposeSwingInspection()
class ComposeSwingRememberMissingInspection : ComposeSwingInspection()
class ComposeSwingRememberReturnTypeInspection : ComposeSwingInspection()
class ComposeSwingRememberSaveableSaverParameterInspection : ComposeSwingInspection()
class ComposeSwingRememberedSwingModifierInspection : ComposeSwingInspection()
class ComposeSwingRetainRememberObserverInspection : ComposeSwingInspection()
class ComposeSwingRetainUnitTypeInspection : ComposeSwingInspection()
class ComposeSwingRetainingDoNotRetainTypeInspection : ComposeSwingInspection()
class ComposeSwingRevealApiBypassedInspection : ComposeSwingInspection()
class ComposeSwingStaleRememberUpdatedStateInRememberInspection : ComposeSwingInspection()
class ComposeSwingStateFlowValueCalledInCompositionInspection : ComposeSwingInspection()
class ComposeSwingStateHolderApiBypassedInspection : ComposeSwingInspection()
class ComposeSwingStateParamInspection : ComposeSwingInspection()
class ComposeSwingSwingComponentInComposableSignatureInspection : ComposeSwingInspection()
class ComposeSwingSwingComponentTreeChangedInCompositionInspection : ComposeSwingInspection()
class ComposeSwingSwingInvalidationInCompositionInspection : ComposeSwingInspection()
class ComposeSwingSwingNodeUpdateIgnoresValueInspection : ComposeSwingInspection()
class ComposeSwingSwingModifierFactoryExtensionFunctionInspection : ComposeSwingInspection()
class ComposeSwingSwingModifierFactoryReturnTypeInspection : ComposeSwingInspection()
class ComposeSwingSwingModifierThenInspection : ComposeSwingInspection()
class ComposeSwingSwingModifierUnreferencedReceiverInspection : ComposeSwingInspection()
class ComposeSwingSwingModifierWithoutDefaultInspection : ComposeSwingInspection()
class ComposeSwingSwingNodeFactoryBuildsWrappedComponentInspection : ComposeSwingInspection()
class ComposeSwingSwingNodeFactoryReadsDeclaredValueInspection : ComposeSwingInspection()
class ComposeSwingSwingNodeFactoryReusesComponentInspection : ComposeSwingInspection()
class ComposeSwingSwingNodeMixedWithContentInspection : ComposeSwingInspection()
class ComposeSwingSwingNodeUpdateConditionalCallInspection : ComposeSwingInspection()
class ComposeSwingSwingNodeUpdateRepeatsInvalidationInspection : ComposeSwingInspection()
class ComposeSwingSwingNodeUpdateStoresCallbackInspection : ComposeSwingInspection()
class ComposeSwingSwingNodeUpdateWritesComponentPartInspection : ComposeSwingInspection()
class ComposeSwingSwingStyleWithoutDefaultInspection : ComposeSwingInspection()
class ComposeSwingSynchronousRecursiveValidationInspection : ComposeSwingInspection()
class ComposeSwingThrowawayComponentInspection : ComposeSwingInspection()
class ComposeSwingUnheldColumnComparatorInspection : ComposeSwingInspection()
class ComposeSwingUnnecessaryComposableInspection : ComposeSwingInspection()
class ComposeSwingUnnecessaryLaunchedEffectInspection : ComposeSwingInspection()
class ComposeSwingUnstableCollectionsInspection : ComposeSwingInspection()
class ComposeSwingUnusedAnimatedContentTargetStateInspection : ComposeSwingInspection()
class ComposeSwingUnusedTransitionTargetStateInspection : ComposeSwingInspection()
class ComposeSwingValidateRootOverrideInspection : ComposeSwingInspection()
class ComposeSwingVarsWithoutStateBackingInspection : ComposeSwingInspection()
class ComposeSwingWorkScheduledDuringCompositionInspection : ComposeSwingInspection()

private val coreComposableRules = setOf(
  "BlockingCallInComposition",
  "ComposableNestingDepth",
  "ComposableParamOrder",
  "ConditionHoist",
  "ContentEmitterReturningValues",
  "LambdaParameterEventTrailing",
  "ListenerAddedInComposition",
  "MultipleEmitters",
  "SwingComponentInComposableSignature",
  "SwingComponentTreeChangedInComposition",
  "SwingInvalidationInComposition",
  "ThrowawayComponent",
  "ValidateRootOverride",
  "SynchronousRecursiveValidation",
  "WorkScheduledDuringComposition",
)

private val foundationComposableRules = setOf(
  "ComponentBoundCallInDrawScope",
  "PreferFoundationLayout",
)

private val componentComposableRules = setOf(
  "PreferComposableCells",
)

private val schedulingFunctions = listOf(
  "com.intellij.openapi.application.Application.invokeLater",
  "com.intellij.openapi.application.invokeLater",
  "com.intellij.openapi.wm.ToolWindowManager.invokeLater",
)

private val additionalReportedFunctions = mapOf(
  "BlockingCallInComposition" to listOf(
    "com.intellij.openapi.progress.ProgressManager.runProcessWithProgressSynchronously",
    "com.intellij.platform.ide.progress.runWithModalProgressBlocking",
  ),
  "DirectSchedulingInSwingNode" to schedulingFunctions,
  "SynchronousRecursiveValidation" to listOf(
    "com.intellij.util.ui.UIUtil.layoutRecursively",
  ),
  "WorkScheduledDuringComposition" to schedulingFunctions,
)

private class InspectionRuleConfig(private val ruleId: String) : ComposeSwingRuleConfig {
  override fun <T> valueOrDefault(key: String, default: T): T = default
  override fun valueOrDefault(key: String, default: List<String>): List<String> =
    if (key == "additionalReportedFunctions") additionalReportedFunctions[ruleId] ?: default else default
}

private data class ComposeAnchors(val swingModifier: Boolean, val composable: Boolean)

private val anchorsKey = Key.create<CachedValue<ComposeAnchors>>("compose.inspection.anchors")

private fun availableAnchors(module: Module): ComposeAnchors {
  val project = module.project
  return CachedValuesManager.getManager(project).getCachedValue(module, anchorsKey, {
    val roots = ProjectRootManager.getInstance(project)
    val scope = GlobalSearchScope.moduleWithDependenciesAndLibrariesScope(module)
    val facade = JavaPsiFacade.getInstance(project)
    val anchors = ComposeAnchors(
      facade.findClass("org.jetbrains.compose.swing.modifier.SwingModifier", scope) != null,
      facade.findClass("androidx.compose.runtime.Composable", scope) != null,
    )
    CachedValueProvider.Result.create(anchors, roots, PsiModificationTracker.MODIFICATION_COUNT)
  }, false)
}