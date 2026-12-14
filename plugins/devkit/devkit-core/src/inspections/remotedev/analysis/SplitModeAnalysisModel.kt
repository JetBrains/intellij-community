// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections.remotedev.analysis

import com.intellij.openapi.util.NlsSafe

internal data class ModuleAnalysis(
  val resolvedModuleKind: ResolvedModuleKind,
  val evidence: ModuleKindEvidence = ModuleKindEvidence(),
  val apiUsagePolicy: ApiUsagePolicy = ApiUsagePolicy.DEFAULT,
)

internal enum class ApiUsagePolicy(val id: String) {
  DEFAULT("default"),
  BACKEND_WITH_NON_UI_API_PERMIT("backendWithNonUiApiPermit"),
}

/**
 * Tells if the descriptor directly depends on a frontend or backend platform module, such as `intellij.platform.frontend`.
 * Without such a dependency, a frontend or backend main plugin.xml gets one warning on its root tag instead of the XML warnings.
 */
internal data class ModuleKindEvidence(
  val hasOwnExplicitFrontendDependency: Boolean = false,
  val hasOwnExplicitBackendDependency: Boolean = false,
) {
  val hasOwnExplicitPlatformDependency: Boolean
    get() = hasOwnExplicitFrontendDependency || hasOwnExplicitBackendDependency
}

internal data class ResolvedModuleKind(
  val kind: SplitModeApiRestrictionsService.ModuleKind,
  val reason: ModuleKindReason,
) {
  val reasoning: @NlsSafe String
    get() = reason.toPlainText()
}

internal data class DependencyTrace(
  val cacheKey: String,
  val steps: List<DependencyTraceStep>,
)

internal data class DependencyInfo(
  val name: String,
  val trace: DependencyTrace,
)

/**
 * @property rpcEvidence a dependency path to `intellij.platform.rpc`.
 * Without it, a frontend module resolves to [SplitModeApiRestrictionsService.ModuleKind.LITE_FRONTEND].
 * @property backendBaselineEvidence a dependency path to `intellij.platform.backend.baseline`.
 */
internal data class DependencyFacts(
  val frontendEvidence: DependencyInfo? = null,
  val backendEvidence: DependencyInfo? = null,
  val monolithEvidence: DependencyInfo? = null,
  val rpcEvidence: DependencyInfo? = null,
  val backendBaselineEvidence: DependencyInfo? = null,
) {
  fun evidence(kind: SplitModeApiRestrictionsService.ModuleKind): DependencyInfo? {
    return when (kind) {
      SplitModeApiRestrictionsService.ModuleKind.FRONTEND -> frontendEvidence
      SplitModeApiRestrictionsService.ModuleKind.BACKEND -> backendEvidence
      SplitModeApiRestrictionsService.ModuleKind.MONOLITH -> monolithEvidence
      SplitModeApiRestrictionsService.ModuleKind.BACKEND_BASELINE -> backendBaselineEvidence
      SplitModeApiRestrictionsService.ModuleKind.LITE_FRONTEND,
      SplitModeApiRestrictionsService.ModuleKind.MONOLITH_LIGHT,
      SplitModeApiRestrictionsService.ModuleKind.MIXED,
      SplitModeApiRestrictionsService.ModuleKind.SHARED,
      is SplitModeApiRestrictionsService.ModuleKind.Composite,
        -> null
    }
  }

  fun representativeDependencies(): List<DependencyInfo> {
    return listOfNotNull(monolithEvidence, frontendEvidence, backendEvidence, rpcEvidence, backendBaselineEvidence)
  }
}
