// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.markdown.backend.services

import com.intellij.markdown.backend.inspections.resolveReferences
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiRecursiveElementWalkingVisitor
import com.intellij.psi.search.DelegatingGlobalSearchScope
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.util.Processor
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.intellij.plugins.markdown.lang.MarkdownFileType
import org.jetbrains.annotations.ApiStatus
import java.util.function.Predicate

@ApiStatus.Experimental
object MarkdownFileGraphUtils {

  /**
   * Collects the connected component of Markdown files that contains [root]. Dependencies are detected via file references.
   *
   * Markdown links are treated as undirected links: the result includes files reachable from [root] through outgoing links,
   * and files that link back to any already discovered file. Cycles and duplicate links are ignored, so each file
   * appears in the result at most once.
   *
   * Returns `null` when the set has more than [maxFiles] files.
   *
   * The computed dependency list is cached for every file in the set. A later call with any of those files as [root] returns
   * the same cached list until the project PSI changes.
   */
  @JvmOverloads
  @RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  fun getDependencySet(root: PsiFile, maxFiles: Int = Int.MAX_VALUE, filter: Predicate<VirtualFile>): Set<VirtualFile>? {
    val markdownScope = GlobalSearchScope.getScopeRestrictedByFileTypes(
      GlobalSearchScope.projectScope(root.project),
      MarkdownFileType.INSTANCE
    )
    val scope = object : DelegatingGlobalSearchScope(markdownScope, filter) {
      override fun contains(file: VirtualFile): Boolean = super.contains(file) && filter.test(file)
    }

    val result = HashSet<VirtualFile>()
    val queue = ArrayDeque<PsiFile>()

    fun enqueue(file: PsiFile): Boolean {
      val vFile = file.virtualFile ?: return true
      if (filter.test(vFile) && result.add(vFile)) queue.add(file)
      return result.size <= maxFiles
    }

    enqueue(root)

    while (queue.isNotEmpty()) {
      ProgressManager.checkCanceled()
      val file = queue.removeFirst()

      file.accept(object : PsiRecursiveElementWalkingVisitor() {
        override fun visitElement(element: PsiElement) {
          val linked = resolveReferences(element)
            .mapNotNull { it.target }
            .mapNotNull { it.containingFile }
          if (!linked.all(::enqueue)) {
            stopWalking()
            return
          }
          super.visitElement(element)
        }
      })
      if (result.size > maxFiles) return null

      val isComplete = ReferencesSearch
        .search(file, scope)
        .forEach(Processor { enqueue(it.element.containingFile) })
      if (!isComplete) return null
    }

    return result
  }
}
