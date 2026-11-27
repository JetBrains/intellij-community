// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.editor

import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.StripTrailingSpacesFilter
import com.intellij.openapi.editor.StripTrailingSpacesFilterFactory
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.platform.vcs.patch.lang.psi.PatchFile

/**
 * Keeps every trailing space of a patch file on save.
 *
 * A hunk line is the content of a file, and `PatchReader` compares it to the file when the patch is applied.
 * Thus a space at the end of a context line, or the empty context line `" "`, is a part of the patch.
 *
 * The check is by the file type, not by the language of the PSI.
 * Thus it also covers a patch above the intellisense limit, which has the plain text PSI.
 *
 * A known limit: "Remove trailing blank lines" and "Ensure a line break at the end of the file" do not ask the
 * filters, so they still change a patch.
 */
internal class PatchStripTrailingSpacesFilterFactory : StripTrailingSpacesFilterFactory() {
  override fun createFilter(project: Project?, document: Document): StripTrailingSpacesFilter {
    val file = FileDocumentManager.getInstance().getFile(document)
    return if (PatchFile.hasPatchLanguage(file)) StripTrailingSpacesFilter.NOT_ALLOWED else StripTrailingSpacesFilter.ALL_LINES
  }
}
