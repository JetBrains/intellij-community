// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.ModificationTracker
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.polySymbols.PolyContextName
import com.intellij.psi.PsiFile
import com.intellij.psi.util.CachedValueProvider

/**
 * Gives the names of a PolyContext kind. Register the provider at the `com.intellij.polySymbols.context` extension point
 * with the `kind` attribute only. Then one provider can give each name of the kind.
 *
 * A registration with the deprecated `name` attribute gives only that name, and the deprecated `isEnabled` methods say
 * if the name applies. The deprecated [isForbidden] forbids that name.
 */
interface PolyContextProvider {

  /**
   * Gives each name that the provider can give to a file, independent of the project.
   * If only a `.jb-context` file selects a name, declare the name in the [PolyContextRules] without a condition.
   *
   * The editor of a `.jb-context` file completes these names, and it reports a warning for a name that no provider
   * and no context rule gives. The names have no effect on the detection of the context.
   */
  fun getPossibleContextNames(): Set<PolyContextName> = emptySet()

  /**
   * Gives the name of the context for a particular, parsed file, or `null` if the provider has no name for it.
   * Such files will for example have dedicated JS expressions injected. This API serves for a purpose of enabling the
   * support in particular files, when the support should not be provided on a directory level.
   * It is a responsibility of the context provider to cache value if needed.
   */
  fun getContextName(file: PsiFile): PolyContextName? = null

  /**
   * Gives the name of the context for a particular file, or `null` if the provider has no name for it.
   * This method is used before creating a PsiFile, so it should not try to use PsiManager to find a PsiFile.
   * This API serves for a purpose of enabling the support in particular files, when the support should not be provided
   * on a directory level. It is a responsibility of the context provider to cache value if needed.
   *
   * The [file] can be outside the local file system, for example in memory, in a JAR file,
   * or on the split-mode frontend.
   */
  fun getContextName(project: Project, file: VirtualFile): PolyContextName? = null

  /**
   * Gives the names of the context for files within a particular folder. Amongst others, html files in such folders
   * might be parsed with dedicated parser, so JS expressions will be part of PSI tress instead of being injected.
   * It is a responsibility of the context provider to include all dependencies of the value.
   * The result is being cached.
   *
   * It is important that result is stable as any change will result in full reload of code insight
   * and clear of all caches.
   *
   * Since there might be many contexts of the same kind within the same project, the result gives a proximity score
   * for each name: how far from the parent folder with detected context particular folder is. 0 means that passed
   * [directory] is the root of the project. The name with the lowest proximity wins.
   *
   * @return an empty map if the provider has no name for the folder, otherwise a proximity score for each name
   */
  fun getContextNames(project: Project, directory: VirtualFile): CachedValueProvider.Result<Map<PolyContextName, Int>> =
    CachedValueProvider.Result(emptyMap(), ModificationTracker.NEVER_CHANGED)

  /**
   * Gives the names of the kind that must not apply to a particular file. So plugins can cooperate.
   * This method is used before creating a PsiFile, so it should not try to use PsiManager to find a PsiFile.
   * The result is not cached and therefore the logic should not perform time-consuming tasks, or should cache results
   * on its own.
   *
   * It is important that result is stable as any change will result in full reload of code insight
   * and clear of all caches.
   *
   * A forbidden name does not apply to the file from its directory or from a file name rule.
   * Then the closest name that is not forbidden applies.
   * The names of the file providers, of the file conditions and of a `.jb-context` file stay.
   * Usually a provider forbids only the names that it can give, so the names of other plugins stay.
   *
   * The [contextFile] can be outside the local file system, for example in memory or in a JAR file.
   * Such a file gets the names of the project base directory.
   *
   * A provider with the deprecated `name` attribute uses [isForbidden] in place of this method.
   */
  fun getForbiddenNames(contextFile: VirtualFile, project: Project): Set<PolyContextName> = emptySet()

  /**
   * Forbids the registered context name on a particular file in the local file system.
   * The platform calls this method only for a provider with the deprecated `name` attribute.
   * A forbidden name does not apply to the file from its directory or from a file name rule.
   */
  @Deprecated("Register the provider without a name and override getForbiddenNames(VirtualFile, Project)")
  fun isForbidden(contextFile: VirtualFile, project: Project): Boolean = false

  /**
   * Determines whether a particular, parsed file should have the registered context name enabled.
   */
  @Deprecated("Register the provider without a name and override getContextName(PsiFile)")
  fun isEnabled(file: PsiFile): Boolean = false

  /**
   * Determines whether a particular file in the local file system should have the registered context name enabled.
   */
  @Deprecated("Register the provider without a name and override getContextName(Project, VirtualFile)")
  fun isEnabled(file: VirtualFile, project: Project): Boolean = false

  /**
   * Gives the proximity of the registered context name for files within a particular folder.
   *
   * @return `null` if not enabled, otherwise a proximity score
   */
  @Deprecated("Register the provider without a name and override getContextNames(Project, VirtualFile)")
  fun isEnabled(project: Project, directory: VirtualFile): CachedValueProvider.Result<Int?> =
    CachedValueProvider.Result(null, ModificationTracker.NEVER_CHANGED)

}
