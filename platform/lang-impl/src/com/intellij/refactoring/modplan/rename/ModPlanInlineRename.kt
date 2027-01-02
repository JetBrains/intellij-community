// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan.rename

import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.model.SymbolPointer
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageUtil
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.util.TextOccurrencesUtil
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.jetbrains.annotations.ApiStatus

/**
 * What the inline rename of an element edits in its file, as the IDE edits a member in the editor before the rename, see [find].
 */
@ApiStatus.Internal
sealed interface ModPlanInlineRename {
  /**
   * @param occurrences the ranges of the file that the inline rename edits with the name at the caret, sorted; the name at the caret is
   * not one of them
   * @param commentOccurrences the ranges of the name in the comments and strings of the file, sorted. The inline rename edits them only
   * while [ModPlanRenameOptions.SEARCH_IN_COMMENTS] is on, so the user can switch it in the editor.
   * @param searchInComments the start value of [ModPlanRenameOptions.SEARCH_IN_COMMENTS], as the rename form shows it
   * @param searchTextOccurrences the start value of [ModPlanRenameOptions.SEARCH_TEXT_OCCURRENCES]; null if the rename does not offer it
   */
  data class Accepted(
    val occurrences: List<TextRange>,
    val commentOccurrences: List<TextRange>,
    val searchInComments: Boolean,
    val searchTextOccurrences: Boolean?,
  ) : ModPlanInlineRename

  /** The inline rename is not possible. The caller renames with no inline edit. */
  data object Rejected : ModPlanInlineRename

  /**
   * The inline rename is not possible, and the rename asks the new name in its form first: the rename renames an element with another
   * name, see [ModPlanRenameRefactoring.findRenamedElement].
   *
   * For example, the caret is at `getCount()` in Java, and the rename renames the Kotlin property `count`.
   */
  data object AskNewName : ModPlanInlineRename

  companion object {
    /**
     * The inline rename of [subject] at [nameRange] of [file], with the checks of `InplaceRefactoring.performInplaceRefactoring` and
     * `MemberInplaceRenamer`. The owner of [subject] decides if the language allows it, see
     * [ModPlanRenameProvider.isInlineRenameAvailable]. The ranges come from [ModPlanRenameProvider.findInlineRenameRanges] of the owner of
     * [subject] and of the owner of [renamed]. A range is kept if its text is the text
     * at [nameRange], not the name of [subject]: in Kotlin, `bean.count` renames the Java getter `getCount`.
     *
     * For example, the caret is at the reference `count` of `count + 1`:
     * ```
     * int count = 0;      // an occurrence
     * // count            // a comment occurrence
     * return count + 1;   // the name at the caret
     * ```
     *
     * @param renamed the element that the rename renames instead of [subject], see [ModPlanRenameRefactoring.findRenamedElement]. The
     * caller finds it, so that the substitution runs once.
     * @return [AskNewName] if [renamed] has another name than [subject];
     * [Rejected] if the name is in the prefix or the suffix of an injection, the language allows no inline rename, the file is
     * binary or out of the project, no provider owns [subject], [nameRange] is not a range of [subject], or the file has more ranges than
     * the limit `inplace.rename.segments.limit`
     */
    @JvmStatic
    @RequiresReadLock
    @RequiresBackgroundThread
    fun find(subject: PsiElement, renamed: PsiElement, file: PsiFile, nameRange: TextRange): ModPlanInlineRename {
      // The file is not checked for write access: the language server analyzes a read-only copy of the project.
      if (InjectedLanguageUtil.isInInjectedLanguagePrefixSuffix(subject) || file.fileType.isBinary ||
          !file.manager.isInProject(file)) {
        return Rejected
      }
      val subjectPointer = SymbolPointer.of(subject)
      val owner = ModPlanRenameRefactoring.findOwner(subjectPointer) ?: return Rejected
      // The user types over the name of the subject, so the renamed element must have the same name.
      //   Java getCount(), the rename renames the Kotlin property count  -> AskNewName
      if ((renamed as? PsiNamedElement)?.name != (subject as? PsiNamedElement)?.name) return AskNewName
      if (!owner.isInlineRenameAvailable(subject, file.findElementAt(nameRange.startOffset))) return Rejected
      // The ranges of the subject, and of the element that the rename renames instead, as MemberInplaceRenamer.collectRefs adds them.
      //   Sub.run, the rename renames Base.run  -> the references of Sub.run and of Base.run
      val ranges = owner.findInlineRenameRanges(subjectPointer, file).toMutableList()
      val renamedSubject = if (renamed == subject) subjectPointer else SymbolPointer.of(renamed)
      val renamedOwner = if (renamed == subject) owner else ModPlanRenameRefactoring.findOwner(renamedSubject)
      if (renamed != subject && renamedOwner != null) {
        ranges += renamedOwner.findInlineRenameRanges(renamedSubject, file)
      }
      // The search options of the element that the rename renames, as the rename form starts them.
      val searchValues = renamedOwner?.searchStorage(renamedSubject)?.load(ModPlanOptionValues.EMPTY) ?: ModPlanOptionValues.EMPTY
      val searchInComments = searchValues.get(ModPlanRenameOptions.SEARCH_IN_COMMENTS)
      val text = file.viewProvider.contents
      val name = nameRange.subSequence(text).toString()
      val nameRanges = ranges.filter { it.subSequence(text).contentEquals(name) }.distinct()
      if (nameRange !in nameRanges) return Rejected
      val occurrences = nameRanges.filter { it != nameRange && !it.intersectsStrict(nameRange) }.sortedBy { it.startOffset }
      // The occurrences in comments and strings, as MemberInplaceRenamer.collectAdditionalElementsToRename finds them. They are found also
      // with the search in comments off, so that the option of the settings inlay can turn them on.
      val commentRanges = ArrayList<TextRange>()
      if (Registry.`is`("enable.rename.options.inplace", true)) {
        val injectedLanguageManager = InjectedLanguageManager.getInstance(file.project)
        TextOccurrencesUtil.processUsagesInStringsAndComments(subject, GlobalSearchScope.fileScope(file), name, true) { element, range ->
          commentRanges += injectedLanguageManager.injectedToHost(element, range.shiftRight(element.textRange.startOffset))
          true
        }
      }
      val commentOccurrences = commentRanges
        .filter { it.subSequence(text).contentEquals(name) && it !in nameRanges && !it.intersectsStrict(nameRange) }
        .distinct()
        .sortedBy { it.startOffset }
      val segmentsLimit = Registry.intValue("inplace.rename.segments.limit", -1)
      if (segmentsLimit != -1 && occurrences.size + commentOccurrences.size + 1 > segmentsLimit) return Rejected
      val searchTextOccurrences = if (TextOccurrencesUtil.isSearchTextOccurrencesEnabled(renamed)) {
        searchValues.get(ModPlanRenameOptions.SEARCH_TEXT_OCCURRENCES)
      }
      else {
        null
      }
      return Accepted(occurrences, commentOccurrences, searchInComments, searchTextOccurrences)
    }

    /**
     * Keeps the search options that the user chose in the inline rename, so that the next [find] and the rename form start with them.
     * The settings keep them for the kind of the element, such as a class or a method.
     *
     * @param renamed the element that the rename renames, see [find]
     * @param searchInComments the value of [ModPlanRenameOptions.SEARCH_IN_COMMENTS]; null to keep the old one
     * @param searchTextOccurrences the value of [ModPlanRenameOptions.SEARCH_TEXT_OCCURRENCES]; null to keep the old one
     */
    @JvmStatic
    @RequiresReadLock
    fun rememberSearchOptions(renamed: PsiElement, searchInComments: Boolean?, searchTextOccurrences: Boolean?) {
      val subject = SymbolPointer.of(renamed)
      val storage = ModPlanRenameRefactoring.findOwner(subject)?.searchStorage(subject) ?: return
      var searchValues = storage.load(ModPlanOptionValues.EMPTY)
      if (searchInComments != null) {
        searchValues = searchValues.with(ModPlanRenameOptions.SEARCH_IN_COMMENTS, searchInComments)
      }
      if (searchTextOccurrences != null) {
        searchValues = searchValues.with(ModPlanRenameOptions.SEARCH_TEXT_OCCURRENCES, searchTextOccurrences)
      }
      storage.store(searchValues)
    }
  }
}
