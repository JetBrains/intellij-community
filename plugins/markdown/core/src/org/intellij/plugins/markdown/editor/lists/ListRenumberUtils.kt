// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.intellij.plugins.markdown.editor.lists

import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.util.elementType
import com.intellij.psi.util.endOffset
import com.intellij.psi.util.parentsOfType
import com.intellij.psi.util.siblings
import com.intellij.psi.util.startOffset
import com.intellij.util.text.CharArrayUtil
import org.intellij.plugins.markdown.editor.lists.ListUtils.getLineIndentInnerSpacesLength
import org.intellij.plugins.markdown.editor.lists.ListUtils.getLineIndentRange
import org.intellij.plugins.markdown.editor.lists.ListUtils.getListItemAtLine
import org.intellij.plugins.markdown.editor.lists.ListUtils.items
import org.intellij.plugins.markdown.editor.lists.ListUtils.itemsOnSameLine
import org.intellij.plugins.markdown.editor.lists.ListUtils.list
import org.intellij.plugins.markdown.editor.lists.ListUtils.normalizedMarker
import org.intellij.plugins.markdown.editor.lists.ListUtils.sublists
import org.intellij.plugins.markdown.editor.lists.Replacement.Companion.replaceAllInBulk
import org.intellij.plugins.markdown.editor.lists.Replacement.Companion.replaceSafelyIn
import org.intellij.plugins.markdown.lang.MarkdownElementTypes
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownList
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownListItem
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownListNumber
import org.intellij.plugins.markdown.settings.MarkdownCodeInsightSettings
import org.intellij.plugins.markdown.settings.MarkdownCodeInsightSettings.ListNumberingType
import org.jetbrains.annotations.ApiStatus
import java.util.TreeMap
import java.util.TreeSet

@ApiStatus.Internal
object ListRenumberUtils {
  /** `true` when an edit renumbers each item of a list, and not only the item that it changes. */
  internal val MarkdownCodeInsightSettings.State.renumberWholeLists: Boolean
    get() = renumberListsOnType && when (listNumberingType) {
      ListNumberingType.SEQUENTIAL, ListNumberingType.ONES -> true
      ListNumberingType.PREVIOUS_NUMBER -> false
    }

  /** Returns the number of the item that follows an item with the number [previous]. */
  internal fun ListNumberingType.next(previous: Int): Int = when (this) {
    ListNumberingType.SEQUENTIAL -> previous + 1
    ListNumberingType.ONES -> 1
    ListNumberingType.PREVIOUS_NUMBER -> previous
  }

  internal val MarkdownListItem.previousItem: MarkdownListItem?
    get() = siblings(forward = false, withSelf = false).filterIsInstance<MarkdownListItem>().firstOrNull()

  /**
   * Applies [replacements], which move the items that start on [lines], and then renumbers these items.
   * When [renumberWholeLists] is `true`, it also renumbers the other items of each list that the move changes.
   */
  internal fun applyIndentAndRenumber(file: PsiFile, document: Document, lines: IntRange, replacements: List<Replacement>) {
    val manager = PsiDocumentManager.getInstance(file.project)
    val settings = MarkdownCodeInsightSettings.getInstance().state
    val wholeLists = settings.renumberWholeLists
    val markers = numberedItems(file, document, lines, wholeLists).mapTo(TreeSet()) { document.getLineNumber(it.startOffset) }

    replacements.replaceSafelyIn(document)
    manager.commitDocument(document)

    fun itemsByLine() = numberedItems(file, document, lines, wholeLists).associateBy { document.getLineNumber(it.startOffset) }

    var current = itemsByLine()
    val missing = missingMarkers(file, document, markers - current.keys)
    if (missing.isNotEmpty()) {
      missing.replaceAllInBulk(document)
      manager.commitDocument(document)
      current = itemsByLine()
    }

    // The lines from before the move give both parts of a split list. The lines from after the move give each list that receives an item.
    markers += current.keys
    val items = markers.flatMap { file.getListItemsStartingAtLine(it, document, current[it]) }
    val changes = numberReplacements(items, settings.listNumberingType, document)
    if (changes.isNotEmpty()) changes.replaceAllInBulk(document)
  }

  private fun numberedItems(file: PsiFile, document: Document, lines: IntRange, wholeLists: Boolean): Sequence<MarkdownListItem> {
    val items = if (wholeLists) {
      lines.asSequence()
        .mapNotNull { file.getListItemAtLine(it, document) }
        // A moved item takes its sublists with it. After an unindent, the items below it also go into its sublist.
        .flatMap { it.parentsOfType<MarkdownList>() + if (document.getLineNumber(it.startOffset) in lines) it.sublists else emptyList() }
        .distinct()
        .flatMap { it.items }
    }
    else {
      lines.asSequence().flatMap { file.getListItemsStartingAtLine(it, document) }
    }
    return items.filter { it.markerElement is MarkdownListNumber }
  }

  /** Returns the items that start on [line], from the outermost to the innermost. */
  private fun PsiFile.getListItemsStartingAtLine(
    line: Int,
    document: Document,
    knownItem: MarkdownListItem? = null,
  ): List<MarkdownListItem> {
    val item = knownItem?.takeIf { it.sublists.isEmpty() } ?: getListItemAtLine(line, document) ?: return emptyList()
    val start = document.getLineStartOffset(line)
    return item.itemsOnSameLine(start).toList().asReversed()
  }

  private fun missingMarkers(file: PsiFile, document: Document, markers: Set<Int>): List<Replacement> {
    // Markdown can parse a new sublist as paragraph text until its first number is 1.
    return markers.mapNotNull { line ->
      val item = file.getListItemAtLine(line, document) ?: return@mapNotNull null
      if (document.getLineNumber(item.startOffset) == line) return@mapNotNull null
      numberReplacement(document, document.getLineIndentRange(line).endOffset, 1)
    }
  }

  /** Returns the replacement of the number that starts at [offset] or after the white space at [offset]. */
  private fun numberReplacement(document: Document, offset: Int, number: Int): Replacement? {
    val start = CharArrayUtil.shiftForward(document.charsSequence, offset, " \t")
    val end = CharArrayUtil.shiftForward(document.charsSequence, start, "0123456789")
    if (start == end) return null
    return Replacement(TextRange(start, end), number.toString())
  }

  /**
   * Returns the replacements that renumber [items], which are in document order.
   * An item continues from its previous item. The first item of a nested list gets 1, and the first item of a top-level list keeps its number.
   * When the width of a marker changes, the content of its item moves with it.
   */
  private fun numberReplacements(
    items: List<MarkdownListItem>,
    numbering: ListNumberingType,
    document: Document,
  ): List<Replacement> {
    val file = items.firstOrNull()?.containingFile ?: return emptyList()
    val numbers = HashMap<MarkdownListItem, Int>()
    val replacements = ArrayList<Replacement>()
    // A line can be in several renumbered items, so add up its shifts before the replacement of its indent.
    val shifts = TreeMap<Int, Int>()
    for (item in items) {
      val oldNumber = item.obtainMarkerNumber() ?: continue
      val previous = item.previousItem?.let { numbers[it] ?: it.obtainMarkerNumber() }
      val number = when {
        previous != null -> numbering.next(previous)
        item.list.parent is MarkdownListItem -> 1
        else -> when (numbering) {
          ListNumberingType.ONES -> 1
          ListNumberingType.SEQUENTIAL, ListNumberingType.PREVIOUS_NUMBER -> oldNumber
        }
      }
      numbers[item] = number
      if (number == oldNumber) continue
      val replacement = numberReplacement(document, item.markerElement!!.startOffset, number) ?: continue
      replacements += replacement

      val shift = replacement.str.length - replacement.range.length
      if (shift == 0) continue
      val info = ListItemInfo(item, document)
      for (line in info.lines.first + 1..info.lines.last) {
        val indent = document.getLineIndentInnerSpacesLength(line, file) ?: continue
        if (indent >= info.indentInfo.subItemIndent()) shifts.merge(line, shift, Int::plus)
      }
    }
    for ((line, shift) in shifts) {
      val indent = document.getLineIndentInnerSpacesLength(line, file) ?: continue
      replacements += ListItemIndentInfo(indent, 0).changeLineIndent(line, indent + shift, document, file) ?: continue
    }
    return replacements.sortedBy { it.range.startOffset }
  }

  fun MarkdownList.renumberInBulk(document: Document, recursive: Boolean, restart: Boolean, inWriteAction: Boolean = true, sequentially: Boolean = true) {
    val replacementList = collectReplacements(document, recursive, restart, sequentially).toList()
    if (inWriteAction) {
      runWriteAction {
        replacementList.replaceAllInBulk(document)
      }
    } else {
      replacementList.replaceAllInBulk(document)
    }
  }


  private fun MarkdownList.collectReplacements(document: Document, recursive: Boolean, restart: Boolean, sequentially: Boolean = true): Sequence<Replacement> {
    val line = document.getLineNumber(this.startOffset)
    val firstIndent = document.getLineIndentInnerSpacesLength(line, containingFile)!!
    return renumberingReplacements(
      this,
      ListItemIndentInfo(firstIndent, 0),
      document,
      containingFile,
      recursive,
      restart,
      sequentially
    )
  }

  fun MarkdownListItem.obtainMarkerNumber(): Int? {
    return (markerElement as? MarkdownListNumber)?.number
  }

  private fun renumberingReplacements(list: MarkdownList, listIndentInfo: ListItemIndentInfo, document: Document, file: PsiFile, recursive: Boolean, restart: Boolean, sequentially: Boolean = true): Sequence<Replacement> {
    val firstItem = list.items.first()

    val start = when {
      list.elementType != MarkdownElementTypes.ORDERED_LIST -> null
      restart -> 1
      else -> firstItem.obtainMarkerNumber() ?: error("Failed to obtain first item number")
    }

    val markerFlavor = firstItem.normalizedMarker.trim().last() // . and ) for ordered, + - * for unordered

    var sequence = sequenceOf<Replacement>()
    for ((i, item) in list.items.withIndex()) {
      val oldInfo = ListItemInfo(item, document)

      val marker = when (start) {
        null -> "$markerFlavor "
        else -> "${if (sequentially) start + i else 1}$markerFlavor "
      }

      val newIndentInfo = listIndentInfo.subItem(marker.length)

      val indentReplacement = oldInfo.indentInfo.changeLineIndent(oldInfo.lines.first, newIndentInfo.indent, document, file)!!
      val indentWithMarkerReplacement = Replacement(indentReplacement.range.union(item.markerElement!!.textRange),
                                                    indentReplacement.str + marker)
      sequence += indentWithMarkerReplacement

      var prevLine = oldInfo.lines.first

      if (recursive) for (sublist in item.sublists) {
        val sublistFirstLine = document.getLineNumber(sublist.startOffset)
        val sublistLastLine = document.getLineNumber(sublist.endOffset)

        // indents of non-list content should also be adjusted
        val preContentLines = prevLine + 1 until sublistFirstLine
        sequence += oldInfo.indentInfo
          .changeContentLinesIndent(preContentLines, newIndentInfo.subItemIndent(), document, file)

        sequence += renumberingReplacements(sublist, newIndentInfo, document, file, true, true)
        prevLine = sublistLastLine
      }

      val postContentLines = (prevLine + 1)..oldInfo.lines.last
      sequence += oldInfo.indentInfo.changeContentLinesIndent(postContentLines, newIndentInfo.subItemIndent(), document, file)
    }
    return sequence
  }

  private fun ListItemIndentInfo.changeContentLinesIndent(lines: IntRange,
                                                          newIndent: Int,
                                                          document: Document,
                                                          file: PsiFile): List<Replacement> =
    lines.mapNotNull { line ->
      subItem(0).changeLineIndent(line, newIndent, document, file)
    }

  private operator fun CharSequence.plus(other: CharSequence) =
    StringBuilder(this.length + other.length).append(this).append(other)
}
