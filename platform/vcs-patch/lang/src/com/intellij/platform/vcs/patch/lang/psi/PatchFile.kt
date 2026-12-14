// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.psi

import com.intellij.extapi.psi.PsiFileBase
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.LanguageFileType
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.vcs.patch.lang.PatchLanguage
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.psi.FileViewProvider
import org.jetbrains.annotations.ApiStatus

/**
 * The PSI file of a [PatchLanguage] file. Its children are the [PatchFileSection] elements and the lines outside them:
 * the [PatchTokenTypes] tokens, the [PatchPathLine] elements and the [PatchHunk] elements.
 */
@ApiStatus.Internal
class PatchFile internal constructor(viewProvider: FileViewProvider) : PsiFileBase(viewProvider, PatchLanguage) {
  override fun getFileType(): FileType = viewProvider.fileType

  override fun toString(): String = "PatchFile"

  companion object {
    /**
     * Returns true when [file] has a file type of the Patch language.
     * Unlike `PatchFileType.isPatchFile`, this also accepts another file type of the language.
     */
    fun hasPatchLanguage(file: VirtualFile?): Boolean = (file?.fileType as? LanguageFileType)?.language == PatchLanguage
  }
}
