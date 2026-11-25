// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes.patch

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.FilePath
import org.jetbrains.annotations.ApiStatus

/** Calculates the hashes for the index line of a binary patch file. */
@ApiStatus.Internal
interface PatchHashCalculator {
  /**
   * Returns the hash of [content] in the repository of [file], or `null` if this calculator does not handle [file].
   * A `null` [content] means that the file is absent on this side of the patch.
   */
  fun calculateHash(project: Project, file: FilePath, content: ByteArray?): String?

  companion object {
    private val EP_NAME: ExtensionPointName<PatchHashCalculator> = ExtensionPointName("com.intellij.vcs.patchHashCalculator")

    @JvmStatic
    fun calculateHashIfAny(project: Project, file: FilePath, content: ByteArray?): String? =
      EP_NAME.computeSafeIfAny { calculator -> calculator.calculateHash(project, file, content) }
  }
}