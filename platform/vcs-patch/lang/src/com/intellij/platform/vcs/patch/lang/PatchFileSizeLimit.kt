// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang

import com.intellij.openapi.vfs.limits.ExtensionSizeLimitInfo
import com.intellij.openapi.vfs.limits.FileSizeLimit
import com.intellij.platform.vcs.patch.lang.psi.PatchFile
import com.intellij.platform.vcs.patch.lang.psi.PatchFileSection
import com.intellij.platform.vcs.patch.lang.psi.PatchHunk

/**
 * Raises the intellisense limit of a `patch` or `diff` file to the content load limit, so a large patch gets a [PatchFile].
 * The limit also applies to a light file of [com.intellij.psi.PsiFileFactory.createFileFromText].
 * The [PatchFileSection] and [PatchHunk] nodes keep the first daemon run of a large patch linear.
 * A flat tree of line leaves makes it quadratic.
 */
internal class PatchFileSizeLimit : FileSizeLimit {
  override val acceptableExtensions: List<String> = listOf("patch", "diff")

  override fun getLimits(): ExtensionSizeLimitInfo = ExtensionSizeLimitInfo(
    intellijSense = FileSizeLimit.getDefaultContentLoadLimit(),
  )
}
