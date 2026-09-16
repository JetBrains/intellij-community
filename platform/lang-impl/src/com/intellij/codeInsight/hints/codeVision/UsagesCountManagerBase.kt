// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hints.codeVision

import com.intellij.concurrency.ConcurrentCollectionFactory
import com.intellij.openapi.Disposable
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiTreeAnyChangeAbstractAdapter
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.SearchScope
import com.intellij.psi.util.PsiUtilCore
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.ApiStatus.OverrideOnly
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentMap

@ApiStatus.Experimental
@OverrideOnly
abstract class UsagesCountManagerBase<ELEMENT>(project: Project, private val configuration: UsageCounterConfigurationBase<ELEMENT>): Disposable {
  private val externalUsagesCache: ConcurrentMap<PsiFile, FileUsagesCache> = configuration.createCacheMap()

  init {
    val listener = psiTreeAnyChangeAbstractAdapter()
    PsiManager.getInstance(project).addPsiTreeChangeListenerBackgroundable(listener, this)
  }

  private fun psiTreeAnyChangeAbstractAdapter() = object : PsiTreeAnyChangeAbstractAdapter() {
    override fun onChange(psiFile: PsiFile?) {
      psiFile?.virtualFile ?: return
      val valueToKeep = externalUsagesCache[psiFile]
      externalUsagesCache.clear()
      if (valueToKeep != null) {
        externalUsagesCache[psiFile] = valueToKeep
      }
    }
  }

  /**
   * Counts the number of usages of a specified member.
   * Cache contains number of usages outside the current file on hard ref.
   * On any change in file, the cache is cleared everywhere but in this file.
   * The count skips Markdown files, because a mention in documentation is not a usage in code.
   * The skip also keeps the search from parsing each Markdown file that holds the member name.
   * Returns [Int.MAX_VALUE] if the count exceeds the display cap,
   * negative value if the search is disabled, or the number of usages in the normal case.
   */
  fun countMemberUsages(file: PsiFile, member: ELEMENT): Int {
    val virtualFile = PsiUtilCore.getVirtualFile(file)
    if (virtualFile == null) {
      return configuration.countUsages(file, findSupers(member), allScopeWithoutMarkdown(file.project))
    }
    return externalUsagesCache.getOrPut(file) { FileUsagesCache(configuration) }.countMemberUsagesCached(file, member)
  }

  protected abstract fun findSupers(member: ELEMENT): List<ELEMENT>
  protected abstract fun getKey(member: ELEMENT): String?

  override fun dispose() {}

  private inner class FileUsagesCache(private val configuration: UsageCounterConfigurationBase<ELEMENT>) {
    private val externalUsagesCache: ConcurrentMap<String, Int> = ConcurrentHashMap()

    fun countMemberUsagesCached(file: PsiFile, member: ELEMENT): Int {
      val key = getKey(member)
      val superMembers = findSupers(member)
      if (key == null) {
        return configuration.countUsages(file, superMembers, allScopeWithoutMarkdown(file.project))
      }
      //external usages should be counted first to ensure heavy cases are skipped and to avoid freezes in ScopeOptimizer
      //CompilerReferenceServiceBase#getScopeWithCodeReferences method invokes kotlin resolve and can be very slow
      val externalUsages = externalUsagesCache.getOrPut(key) {
        configuration.countUsages(file, superMembers, externalScopeWithoutMarkdown(file))
      }
      // a negative value means "not computed", Int.MAX_VALUE means "exceeded the display cap"; in both cases
      // propagate the sentinel as-is instead of summing (also avoids Int overflow on the addition below)
      if (externalUsages < 0 || externalUsages == Int.MAX_VALUE) return externalUsages
      val localUsages = configuration.countUsages(file, superMembers, LocalSearchScope(file))
      if (localUsages < 0 || localUsages == Int.MAX_VALUE) return localUsages
      return externalUsages + localUsages
    }
  }
}

private const val MARKDOWN_FILE_TYPE_NAME = "Markdown" // the name of MarkdownFileType in the Markdown plugin

private fun allScopeWithoutMarkdown(project: Project): GlobalSearchScope {
  return withoutMarkdown(GlobalSearchScope.allScope(project), project)
}

private fun externalScopeWithoutMarkdown(file: PsiFile): GlobalSearchScope {
  return withoutMarkdown(GlobalSearchScope.notScope(GlobalSearchScope.fileScope(file)), file.project)
}

/**
 * Returns [scope] without the Markdown files.
 * The result has the same unloaded modules as [scope].
 */
private fun withoutMarkdown(scope: GlobalSearchScope, project: Project): GlobalSearchScope {
  val markdownFileType = FileTypeManager.getInstance().findFileTypeByName(MARKDOWN_FILE_TYPE_NAME) ?: return scope
  val markdownScope = GlobalSearchScope.getScopeRestrictedByFileTypes(GlobalSearchScope.everythingScope(project), markdownFileType)
  return scope.intersectWith(GlobalSearchScope.notScope(markdownScope))
}

@ApiStatus.Experimental
@OverrideOnly
interface UsageCounterConfigurationBase<ELEMENT> {
  /**
   * Creates the map that holds the usage cache of each file.
   */
  fun <K: Any, V: Any> createCacheMap(): ConcurrentMap<K, V> {
    return ConcurrentCollectionFactory.createConcurrentWeakKeySoftValueMap()
  }

  /**
   * Returns the number of usages, or one of two sentinels: a negative value when the count could not be
   * computed, and [Int.MAX_VALUE] when the count exceeded the display cap (rendered as "N+").
   * For the usages in [file] alone, the [scope] is a [LocalSearchScope] of [file].
   * In the other calls, the [scope] is a [GlobalSearchScope].
   */
  fun countUsages(file: PsiFile, members: List<ELEMENT>, scope: SearchScope): Int
}
