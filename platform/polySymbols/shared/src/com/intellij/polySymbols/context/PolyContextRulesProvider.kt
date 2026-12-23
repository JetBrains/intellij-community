// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.annotations.TestOnly

/**
 * Gives the [PolyContextRules] of a folder. Register the provider at the `com.intellij.polySymbols.contextRulesProvider`
 * extension point. Extend [StaticPolyContextRulesProvider] if the rules do not depend on the project or on the folder.
 *
 * Use a [PolyContextProvider] to calculate a proximity or to forbid a name for a file.
 */
interface PolyContextRulesProvider {

  /**
   * Gives the rules for the files directly in [directory].
   *
   * The [directory] is `null` for a file without a folder, for example a file in memory in the default project.
   * Only the conditions on the file have an effect on such a file: the file extensions, the file name patterns,
   * [PolyContextKindRules.EnablementRulesBuilder.psiFile] and [PolyContextKindRules.EnablementRulesBuilder.virtualFile].
   *
   * It is important that the result is stable, because a change causes a full reload of code insight and clears all caches.
   * If two names of a kind have the same proximity, the first name wins.
   */
  fun getContextRules(project: Project, directory: VirtualFile?): List<PolyContextRules>

  companion object {

    @TestOnly
    @JvmField
    val EP_NAME: ExtensionPointName<PolyContextRulesProvider> =
      ExtensionPointName("com.intellij.polySymbols.contextRulesProvider")

  }

}
