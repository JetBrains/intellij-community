// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.markdown.backend.lang.references

import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.ModificationTracker
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.search.FileTypeIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.util.indexing.FileBasedIndex
import org.intellij.plugins.markdown.lang.MarkdownFileType
import org.intellij.plugins.markdown.lang.MarkdownLanguage
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
object MarkdownProjectUtils {
  @JvmStatic
  fun hasMarkdownFiles(project: Project): Boolean {
    return CachedValuesManager.getManager(project).getCachedValue(project) {
      CachedValueProvider.Result.create(
        FileTypeIndex.containsFileOfType(MarkdownFileType.INSTANCE, GlobalSearchScope.projectScope(project)),
        PsiModificationTracker.getInstance(project).forLanguages { it.isKindOf(MarkdownLanguage.INSTANCE) }
      )
    }
  }

  /**
   * Returns a scope that lists the Markdown files of [project].
   * A word search in this scope checks only these files. A scope restricted by the file type checks the type of each file with the word.
   */
  internal fun getMarkdownFilesScope(project: Project): GlobalSearchScope {
    return CachedValuesManager.getManager(project).getCachedValue(project) {
      val files = FileTypeIndex.getFiles(MarkdownFileType.INSTANCE, GlobalSearchScope.projectScope(project))
      CachedValueProvider.Result.create(
        GlobalSearchScope.filesWithoutLibrariesScope(project, files),
        VirtualFileManager.VFS_STRUCTURE_MODIFICATIONS,
        ProjectRootManager.getInstance(project),
        DumbService.getInstance(project).modificationTracker,
        getFileTypeIndexTracker(project),
      )
    }
  }

  /** The type of a file can change without a VFS structure change, for example when the user overrides it. */
  private fun getFileTypeIndexTracker(project: Project): ModificationTracker = ModificationTracker {
    @Suppress("DEPRECATION")
    FileBasedIndex.getInstance().getIndexModificationStamp(FileTypeIndex.NAME, project)
  }
}
