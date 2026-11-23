// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections.remotedev.analysis

import com.intellij.devkit.core.icons.DevkitCoreIcons.BackendModule
import com.intellij.devkit.core.icons.DevkitCoreIcons.FrontendModule
import com.intellij.devkit.core.icons.DevkitCoreIcons.SharedModule
import com.intellij.icons.AllIcons
import com.intellij.lang.xml.XMLLanguage
import com.intellij.openapi.application.smartReadAction
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.xml.XmlFile
import com.intellij.ui.IconDeferrer
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.idea.devkit.util.DescriptorUtil
import javax.swing.Icon

@ApiStatus.Internal
object SplitModeModuleKindIcons {
  @JvmStatic
  fun getDescriptorIcon(descriptorFile: PsiFile): Icon? {
    val fastIcon = getFastDescriptorIcon(descriptorFile) ?: return null
    if (!isAccurateIconsEnabled() || DumbService.isDumb(descriptorFile.project)) return fastIcon

    val virtualFile = descriptorFile.virtualFile ?: return fastIcon
    return IconDeferrer.getInstance().deferAsync(fastIcon, DescriptorIconDeferredKey(descriptorFile.project, virtualFile)) {
      getAccurateDescriptorIcon(descriptorFile, fastIcon)
    }
  }

  @JvmStatic
  fun getKindIcon(kindId: SplitModeApiRestrictionsService.ModuleKind, descriptorFileName: String): Icon? {
    @Suppress("IntroduceWhenSubject")
    return when {
      kindId == SplitModeApiRestrictionsService.ModuleKind.SHARED && descriptorFileName == "plugin.xml" -> AllIcons.Nodes.Plugin
      kindId == SplitModeApiRestrictionsService.ModuleKind.SHARED && followsSharedModuleNamingConvention(descriptorFileName) -> SharedModule
      kindId == SplitModeApiRestrictionsService.ModuleKind.SHARED -> null
      kindId == SplitModeApiRestrictionsService.ModuleKind.FRONTEND
      || kindId == SplitModeApiRestrictionsService.ModuleKind.LITE_FRONTEND -> FrontendModule
      kindId == SplitModeApiRestrictionsService.ModuleKind.BACKEND
      || kindId == SplitModeApiRestrictionsService.ModuleKind.BACKEND_BASELINE -> BackendModule
      else -> null
    }
  }

  // heuristic to avoid using split mode specific shared module icon for any module that is technically shared
  private fun followsSharedModuleNamingConvention(moduleName: @NlsSafe String): Boolean {
    return moduleName.endsWith(".shared.xml") || moduleName.endsWith(".common.xml") || moduleName.contains(".frontback")
  }

  private fun isAccurateIconsEnabled(): Boolean {
    return RegistryManager.getInstance().`is`("devkit.split.mode.custom.icons")
  }

  private fun getFastDescriptorIcon(descriptorFile: PsiFile): Icon? {
    val kind = getOrComputeModuleKindFast(descriptorFile) ?: return null
    return getKindIcon(kind, descriptorFile.name)
  }

  private suspend fun getAccurateDescriptorIcon(descriptorFile: PsiFile, fastIcon: Icon): Icon {
    return smartReadAction(descriptorFile.project) {
      computeAccurateDescriptorIcon(descriptorFile, fastIcon)
    }
  }

  /**
   * Returns the icon that [getDescriptorIcon] shows after the evaluation of its deferred icon.
   * Call it in a read action in smart mode.
   */
  @RequiresReadLock
  internal fun computeAccurateDescriptorIcon(descriptorFile: PsiFile, fastIcon: Icon): Icon {
    val kind = recognizeSplitModeModuleKind(descriptorFile)?.kind
    return kind?.let { getKindIcon(it, descriptorFile.name) } ?: fastIcon
  }

  private fun recognizeLightweightModuleKind(descriptorFile: PsiFile): SplitModeApiRestrictionsService.ModuleKind? {
    val directDependencyNames = collectDirectDependencyNames(descriptorFile)
    val explicitDependencyKinds = directDependencyNames.mapNotNullTo(LinkedHashSet(), ::recognizeExplicitDependencyKind)
    return when {
      explicitDependencyKinds.size > 1 -> SplitModeApiRestrictionsService.ModuleKind.MIXED
      explicitDependencyKinds.size == 1 -> explicitDependencyKinds.single()
      directDependencyNames.any(::isBackendBaselineDependency) -> SplitModeApiRestrictionsService.ModuleKind.BACKEND_BASELINE
      else -> inferModuleKindFromFileName(descriptorFile.name)
    }
  }

  private fun getOrComputeModuleKindFast(descriptorFile: PsiFile): SplitModeApiRestrictionsService.ModuleKind? {
    return CachedValuesManager.getCachedValue(descriptorFile) {
      CachedValueProvider.Result.create(
        recognizeLightweightModuleKind(descriptorFile),
        descriptorFile.manager.modificationTracker.forLanguage(XMLLanguage.INSTANCE),
      )
    }
  }

  private fun collectDirectDependencyNames(descriptorFile: PsiFile): List<String> {
    val xmlFile = descriptorFile as? XmlFile ?: return emptyList()
    val ideaPlugin = DescriptorUtil.getIdeaPlugin(xmlFile) ?: return emptyList()
    return SplitModeDescriptorDependencyAnalyzer.collectDirectDependencyNames(ideaPlugin).toList()
  }

  private fun inferModuleKindFromFileName(descriptorFileName: @NlsSafe String): SplitModeApiRestrictionsService.ModuleKind? {
    return when {
      descriptorFileName == "plugin.xml" -> SplitModeApiRestrictionsService.ModuleKind.SHARED
      descriptorFileName.endsWith(".frontend.xml") || descriptorFileName.endsWith(".frontend.split.xml") -> SplitModeApiRestrictionsService.ModuleKind.FRONTEND
      descriptorFileName.endsWith(".backend.xml") || descriptorFileName.endsWith(".backend.split.xml") -> SplitModeApiRestrictionsService.ModuleKind.BACKEND
      descriptorFileName.endsWith(".backend.baseline.xml") -> SplitModeApiRestrictionsService.ModuleKind.BACKEND_BASELINE
      followsSharedModuleNamingConvention(descriptorFileName) -> SplitModeApiRestrictionsService.ModuleKind.SHARED
      else -> null
    }
  }
}

private data class DescriptorIconDeferredKey(
  val project: Project,
  val virtualFile: VirtualFile,
)
