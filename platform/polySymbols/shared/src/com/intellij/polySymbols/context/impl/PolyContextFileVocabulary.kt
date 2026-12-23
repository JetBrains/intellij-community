// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context.impl

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.polySymbols.PolyContextKind
import com.intellij.polySymbols.PolyContextName
import org.jetbrains.annotations.ApiStatus

/**
 * The keys and the values that have an effect in a `.jb-context` file.
 */
@ApiStatus.Internal
class PolyContextFileVocabulary internal constructor(
  /**
   * The known names of each context kind. The set is empty for a kind whose provider declares no names.
   */
  val names: Map<PolyContextKind, Set<PolyContextName>>,
  /**
   * The keys that override a package version, for example `node-packages:@angular/core`.
   */
  val packageKeys: Set<String>,
  /**
   * The dependencies of a cached value that uses the vocabulary.
   */
  val dependencies: List<Any>,
) {
  companion object {
    /**
     * Tells if [file] has the name of a context file, also the legacy name.
     */
    fun isContextFile(file: VirtualFile): Boolean =
      !file.isDirectory && isContextFileName(file.name)

    /**
     * Gives the vocabulary of a context file in [directory].
     */
    fun create(project: Project, directory: VirtualFile): PolyContextFileVocabulary =
      buildContextFileVocabulary(project, directory)
  }
}
