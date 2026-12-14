// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections.remotedev.analysis

import com.intellij.lang.xml.XMLLanguage
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.roots.ProjectRootModificationTracker
import com.intellij.openapi.util.Key
import com.intellij.psi.PsiManager
import com.intellij.psi.util.CachedValue
import com.intellij.psi.util.CachedValueProvider.Result
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.xml.XmlFile
import org.jetbrains.idea.devkit.module.PluginModuleType
import org.jetbrains.idea.devkit.util.DescriptorUtil

private val MODULE_ID_ANALYSIS_KEY =
  Key.create<CachedValue<ModuleAnalysis>>("SplitModeModuleKindResolver.moduleIdAnalysis")

private val MODULE_DESCRIPTOR_ANALYSIS_KEY =
  Key.create<CachedValue<ModuleAnalysis>>("SplitModeModuleKindResolver.moduleDescriptorAnalysis")

internal object SplitModeModuleKindResolver {
  fun doesApiKindMatchExpectedModuleKind(
    actualApiUsageModuleKind: ResolvedModuleKind,
    expectedKind: SplitModeApiRestrictionsService.ModuleKind,
  ): Boolean {
    return expectedKind.accepts(actualApiUsageModuleKind.kind)
  }

  fun isApiUsageAllowed(
    actualModuleAnalysis: ModuleAnalysis,
    apiRestriction: SplitModeApiRestrictionsService.ApiRestrictionMatch,
  ): Boolean {
    val actualModuleKind = actualModuleAnalysis.resolvedModuleKind
    return doesApiKindMatchExpectedModuleKind(actualModuleKind, apiRestriction.targetModuleKind)
           || actualModuleKind.kind == SplitModeApiRestrictionsService.ModuleKind.BACKEND
           && actualModuleAnalysis.apiUsagePolicy == ApiUsagePolicy.BACKEND_WITH_NON_UI_API_PERMIT
           && apiRestriction.restrictionKind == SplitModeApiRestrictionsService.ApiRestrictionKind.GENERIC_PLATFORM_API
  }

  /**
   * Returns the analysis of the own descriptor of [module].
   *
   * The platform holds the result in the user data of [module].
   * Therefore, the provider must capture no PSI element.
   */
  fun getOrComputeModuleAnalysis(module: Module): ModuleAnalysis {
    if (findOwnDescriptor(module) == null) {
      return ModuleAnalysis(ResolvedModuleKind(SplitModeApiRestrictionsService.ModuleKind.SHARED, ModuleKindReason.None))
    }

    return CachedValuesManager.getManager(module.project).getCachedValue(module, MODULE_ID_ANALYSIS_KEY, {
      val project = module.project
      Result.create(
        computeModuleAnalysis(module, null),
        ProjectRootModificationTracker.getInstance(project),
        PsiManager.getInstance(project).modificationTracker.forLanguage(XMLLanguage.INSTANCE),
        SplitModeApiRestrictionsService.getInstance(project).getModificationTracker(),
      )
    }, false)
  }

  /**
   * Returns the analysis of [descriptorFile].
   *
   * The platform holds the result in the user data of [descriptorFile].
   * Therefore, the provider must capture no module, and it resolves the module itself.
   * A module is not a stable function of a descriptor file.
   */
  fun getOrComputeDescriptorAnalysis(descriptorFile: XmlFile): ModuleAnalysis {
    return CachedValuesManager.getManager(descriptorFile.project).getCachedValue(descriptorFile, MODULE_DESCRIPTOR_ANALYSIS_KEY, {
      val project = descriptorFile.project
      Result.create(
        computeDescriptorAnalysis(descriptorFile),
        ProjectRootModificationTracker.getInstance(project),
        PsiManager.getInstance(project).modificationTracker.forLanguage(XMLLanguage.INSTANCE),
        SplitModeApiRestrictionsService.getInstance(project).getModificationTracker(),
      )
    }, false)
  }

  private fun computeDescriptorAnalysis(descriptorFile: XmlFile): ModuleAnalysis {
    val module = ModuleUtilCore.findModuleForPsiElement(descriptorFile) ?: return ModuleAnalysis(ResolvedModuleKind(SplitModeApiRestrictionsService.ModuleKind.SHARED, ModuleKindReason.None))
    return computeModuleAnalysis(module, descriptorFile)
  }

  private fun findOwnDescriptor(module: Module): XmlFile? {
    return PluginModuleType.getContentModuleDescriptorXml(module) ?: PluginModuleType.getPluginXml(module)
  }

  private fun computeModuleAnalysis(module: Module, descriptorFile: XmlFile?): ModuleAnalysis {
    val xmlDescriptor = descriptorFile ?: findOwnDescriptor(module)
    if (xmlDescriptor == null) {
      return ModuleAnalysis(ResolvedModuleKind(SplitModeApiRestrictionsService.ModuleKind.SHARED, ModuleKindReason.None))
    }

    val parsedXmlDescriptor = DescriptorUtil.getIdeaPlugin(xmlDescriptor)
    val predefinedModuleKind =
      SplitModeApiRestrictionsService.getInstance(module.project).getPredefinedModuleKind(module, xmlDescriptor, parsedXmlDescriptor)
    if (predefinedModuleKind != null) {
      return ModuleAnalysis(
        resolvedModuleKind = ResolvedModuleKind(predefinedModuleKind.moduleKind, ModuleKindReason.Predefined(predefinedModuleKind.reasoning)),
        apiUsagePolicy = predefinedModuleKind.apiUsagePolicy,
      )
    }
    if (parsedXmlDescriptor == null) {
      return ModuleAnalysis(ResolvedModuleKind(SplitModeApiRestrictionsService.ModuleKind.SHARED, ModuleKindReason.None))
    }

    val ownDependencyFacts =
      SplitModeDescriptorDependencyAnalyzer.getOrComputeOwnDescriptorDependencyFacts(parsedXmlDescriptor, mutableMapOf())
    val directDependencyNames = SplitModeDescriptorDependencyAnalyzer.collectDirectDependencyNames(parsedXmlDescriptor).toSet()
    val dependencyAnalysis = DependencyAnalysis(
      analysisTarget = AnalysisTarget(module.name, descriptorFile?.name),
      ownFacts = ownDependencyFacts,
      hasOwnExplicitFrontendDependency = directDependencyNames.any(::isExplicitFrontendDependency),
      hasOwnExplicitBackendDependency = directDependencyNames.any(::isExplicitBackendDependency),
      hasOwnExplicitMonolithDependency = directDependencyNames.any(::isExplicitMonolithDependency),
    )
    return ModuleAnalysis(
      resolvedModuleKind = computeResolvedModuleKind(dependencyAnalysis),
      evidence = dependencyAnalysis.toEvidence(),
    )
  }

  private fun computeResolvedModuleKind(dependencyAnalysis: DependencyAnalysis): ResolvedModuleKind {
    return when {
      dependencyAnalysis.hasOwnExplicitMonolithDependency -> ResolvedModuleKind(
        SplitModeApiRestrictionsService.ModuleKind.MONOLITH,
        dependencyAnalysis.buildOwnReasoning(SplitModeApiRestrictionsService.ModuleKind.MONOLITH, true),
      )
      dependencyAnalysis.hasOwnMonolithEvidence -> ResolvedModuleKind(
        SplitModeApiRestrictionsService.ModuleKind.MONOLITH,
        dependencyAnalysis.buildOwnReasoning(SplitModeApiRestrictionsService.ModuleKind.MONOLITH, false),
      )
      dependencyAnalysis.hasMixedDependencies -> ResolvedModuleKind(
        SplitModeApiRestrictionsService.ModuleKind.MIXED,
        dependencyAnalysis.buildMixedReasoning(),
      )
      dependencyAnalysis.hasOwnExplicitFrontendDependency -> dependencyAnalysis.resolveFrontendKind(true)
      dependencyAnalysis.hasOwnExplicitBackendDependency -> ResolvedModuleKind(
        SplitModeApiRestrictionsService.ModuleKind.BACKEND,
        dependencyAnalysis.buildOwnReasoning(SplitModeApiRestrictionsService.ModuleKind.BACKEND, true),
      )
      dependencyAnalysis.hasOwnFrontendEvidence -> dependencyAnalysis.resolveFrontendKind(false)
      dependencyAnalysis.hasOwnBackendEvidence -> ResolvedModuleKind(
        SplitModeApiRestrictionsService.ModuleKind.BACKEND,
        dependencyAnalysis.buildOwnReasoning(SplitModeApiRestrictionsService.ModuleKind.BACKEND, false),
      )
      else -> ResolvedModuleKind(
        SplitModeApiRestrictionsService.ModuleKind.SHARED,
        dependencyAnalysis.buildSharedReasoning(),
      )
    }
  }
}

private class DependencyAnalysis(
  private val analysisTarget: AnalysisTarget,
  private val ownFacts: DependencyFacts,
  val hasOwnExplicitFrontendDependency: Boolean,
  val hasOwnExplicitBackendDependency: Boolean,
  val hasOwnExplicitMonolithDependency: Boolean,
) {
  val hasOwnFrontendEvidence: Boolean = ownFacts.frontendEvidence != null

  val hasOwnBackendEvidence: Boolean = ownFacts.backendEvidence != null

  /**
   * True when a dependency path leads to a module that loads only in a monolith IDE.
   * The path can be direct, transitive, or end in a predefined monolith module.
   * A module with such a required dependency also loads only in a monolith IDE.
   */
  val hasOwnMonolithEvidence: Boolean = ownFacts.monolithEvidence != null

  private val hasOwnRpcEvidence: Boolean = ownFacts.rpcEvidence != null

  val hasMixedDependencies: Boolean = hasOwnFrontendEvidence && hasOwnBackendEvidence

  fun toEvidence(): ModuleKindEvidence {
    return ModuleKindEvidence(
      hasOwnFrontendEvidence = hasOwnFrontendEvidence,
      hasOwnBackendEvidence = hasOwnBackendEvidence,
      hasOwnExplicitFrontendDependency = hasOwnExplicitFrontendDependency,
      hasOwnExplicitBackendDependency = hasOwnExplicitBackendDependency,
      hasOwnExplicitMonolithDependency = hasOwnExplicitMonolithDependency,
    )
  }

  fun buildOwnReasoning(kind: SplitModeApiRestrictionsService.ModuleKind, explicitOnly: Boolean): ModuleKindReason {
    return ModuleKindReason.OwnDependency(findOwnEvidence(kind, explicitOnly), isRpcMissing = false)
  }

  /**
   * Resolves a frontend module to [SplitModeApiRestrictionsService.ModuleKind.LITE_FRONTEND]
   * when it does not depend on `intellij.platform.rpc`.
   */
  fun resolveFrontendKind(explicitOnly: Boolean): ResolvedModuleKind {
    val evidence = findOwnEvidence(SplitModeApiRestrictionsService.ModuleKind.FRONTEND, explicitOnly)
    val kind =
      if (hasOwnRpcEvidence) SplitModeApiRestrictionsService.ModuleKind.FRONTEND
      else SplitModeApiRestrictionsService.ModuleKind.LITE_FRONTEND
    return ResolvedModuleKind(kind, ModuleKindReason.OwnDependency(evidence, isRpcMissing = !hasOwnRpcEvidence))
  }

  fun buildMixedReasoning(): ModuleKindReason {
    return ModuleKindReason.MixedDependencies(
      frontendEvidence = findOwnEvidence(SplitModeApiRestrictionsService.ModuleKind.FRONTEND, explicitOnly = false),
      backendEvidence = findOwnEvidence(SplitModeApiRestrictionsService.ModuleKind.BACKEND, explicitOnly = false),
    )
  }

  fun buildSharedReasoning(): ModuleKindReason {
    return ModuleKindReason.NoPlatformDependencies(analysisTarget)
  }

  private fun findOwnEvidence(kind: SplitModeApiRestrictionsService.ModuleKind, explicitOnly: Boolean): KindEvidence? {
    val dependencyInfo = ownFacts.evidence(kind) ?: return null
    if (explicitOnly && !isExplicitDependency(kind, dependencyInfo.name)) {
      return null
    }
    return KindEvidence(kind, dependencyInfo)
  }

  private fun isExplicitDependency(kind: SplitModeApiRestrictionsService.ModuleKind, dependencyName: String): Boolean {
    return when (kind) {
      SplitModeApiRestrictionsService.ModuleKind.FRONTEND -> isExplicitFrontendDependency(dependencyName)
      SplitModeApiRestrictionsService.ModuleKind.BACKEND -> isExplicitBackendDependency(dependencyName)
      SplitModeApiRestrictionsService.ModuleKind.MONOLITH -> isExplicitMonolithDependency(dependencyName)
      else -> false
    }
  }
}
