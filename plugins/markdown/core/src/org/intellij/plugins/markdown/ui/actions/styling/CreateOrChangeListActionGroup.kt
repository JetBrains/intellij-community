package org.intellij.plugins.markdown.ui.actions.styling

import com.intellij.application.options.CodeStyle
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.client.currentSessionOrNull
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Caret
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.component1
import com.intellij.openapi.util.component2
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.util.application
import org.intellij.plugins.markdown.MarkdownBundle.messagePointer
import org.intellij.plugins.markdown.MarkdownIcons
import org.intellij.plugins.markdown.editor.runForEachCaret
import org.intellij.plugins.markdown.editor.lists.ListUtils.getListItemAt
import org.intellij.plugins.markdown.editor.lists.ListUtils.items
import org.intellij.plugins.markdown.editor.lists.ListUtils.list
import org.intellij.plugins.markdown.editor.lists.ListUtils.sublists
import org.intellij.plugins.markdown.editor.lists.Replacement
import org.intellij.plugins.markdown.editor.lists.Replacement.Companion.replaceSafelyIn
import org.intellij.plugins.markdown.lang.MarkdownTokenTypes
import org.intellij.plugins.markdown.lang.formatter.settings.MarkdownCustomCodeStyleSettings
import org.intellij.plugins.markdown.lang.psi.MarkdownPsiElementFactory
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownBlockQuote
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownList
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownListItem
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownListNumber
import org.intellij.plugins.markdown.lang.psi.util.hasType
import org.jetbrains.annotations.Nls
import java.util.function.Supplier
import javax.swing.Icon

/**
 * Not expected to be used directly.
 * Check [CreateOrChangeListPopupAction].
 */
internal class CreateOrChangeListActionGroup: DefaultActionGroup(
  UnorderedList(),
  OrderedList(),
  CheckmarkList()
) {
  init {
    templatePresentation.isPopupGroup = true
  }

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(event: AnActionEvent) {
    val session = application.currentSessionOrNull
    if (session?.isRemote == true) {
      event.presentation.isEnabledAndVisible = false
      return
    }
  }

  class OrderedList: CreateListImpl(
    text = messagePointer("markdown.create.list.popup.ordered.action.text"),
    icon = MarkdownIcons.EditorActions.NumberedList
  ) {
    override fun isSameMarker(markerElement: PsiElement, style: MarkdownCustomCodeStyleSettings): Boolean {
      return !hasCheckbox(markerElement) && obtainMarkerText(markerElement)?.toIntOrNull() != null &&
             hasForcedDelimiter(markerElement, style)
    }

    override fun createMarkerText(index: Int, style: MarkdownCustomCodeStyleSettings): String {
      return orderedMarkerText(index, style)
    }
  }

  class UnorderedList: CreateListImpl(
    text = messagePointer("markdown.create.list.popup.unordered.action.text"),
    icon = MarkdownIcons.EditorActions.BulletList
  ) {
    override fun isSameMarker(markerElement: PsiElement, style: MarkdownCustomCodeStyleSettings): Boolean {
      val bullet = obtainMarkerText(markerElement)?.singleOrNull() ?: return false
      if (hasCheckbox(markerElement) || bullet !in BULLETS) {
        return false
      }
      val forcedBullet = style.unorderedListMarker.bullet
      return forcedBullet == null || bullet == forcedBullet
    }

    override fun createMarkerText(index: Int, style: MarkdownCustomCodeStyleSettings): String {
      return (style.unorderedListMarker.bullet ?: DEFAULT_BULLET).toString()
    }
  }

  class CheckmarkList: CreateListImpl(
    text = messagePointer("markdown.create.list.popup.checkmark.action.text"),
    icon = MarkdownIcons.EditorActions.CheckmarkList
  ) {
    override fun isSameMarker(markerElement: PsiElement, style: MarkdownCustomCodeStyleSettings): Boolean {
      return hasCheckbox(markerElement) && hasForcedDelimiter(markerElement, style)
    }

    override fun createMarkerText(index: Int, style: MarkdownCustomCodeStyleSettings): String {
      return "${orderedMarkerText(index, style)} [ ]"
    }

    override fun processListElement(originalChild: MarkdownListItem, index: Int, style: MarkdownCustomCodeStyleSettings): PsiElement {
      val originalMarker = originalChild.markerElement ?: return originalChild
      if (hasCheckbox(originalMarker)) {
        originalMarker.replace(MarkdownPsiElementFactory.createListMarker(originalChild.project, orderedMarkerText(index, style)))
        return originalChild
      }
      val (marker, checkbox) = MarkdownPsiElementFactory.createListMarkerWithCheckbox(
        originalChild.project,
        orderedMarkerText(index, style),
        true
      )
      val addedMarker = originalMarker.replace(marker)
      originalChild.addAfter(checkbox, addedMarker)
      return originalChild
    }
  }

  abstract class CreateListImpl(
    text: Supplier<@Nls String>,
    description: Supplier<@Nls String> = text,
    icon: Icon
  ): ToggleAction(text, description, icon) {
    override fun setSelected(event: AnActionEvent, state: Boolean) {
      val project = event.project ?: return
      val editor = event.getData(CommonDataKeys.EDITOR) ?: return
      val file = event.getData(CommonDataKeys.PSI_FILE) ?: return
      val document = editor.document
      val style = CodeStyle.getCustomSettings(file, MarkdownCustomCodeStyleSettings::class.java)
      WriteCommandAction.writeCommandAction(project, file)
        .withName(templatePresentation.text)
        .run<RuntimeException> {
          editor.caretModel.runForEachCaret(reverseOrder = true) { caret ->
            PsiDocumentManager.getInstance(project).commitDocument(document)
            val list = findList(file, document, caret.selectionStart)
            when {
              state && list == null -> createListFromText(project, document, caret, style)
              state && list != null -> replaceList(list, style)
              !state && list != null -> replaceListWithText(document, list, caret.selectionStart, caret.selectionEnd)
            }
          }
        }
    }

    override fun isSelected(event: AnActionEvent): Boolean {
      val file = event.getData(CommonDataKeys.PSI_FILE) ?: return false
      val editor = event.getData(CommonDataKeys.EDITOR) ?: return false
      val document = editor.document
      val carets = SelectionUtil.obtainCaretSnapshots(this, event, editor)
      if (carets.isEmpty()) {
        return false
      }
      val style = CodeStyle.getCustomSettings(file, MarkdownCustomCodeStyleSettings::class.java)
      return carets.all { caret ->
        val list = findList(file, document, caret.offset) ?: return@all false
        val marker = list.items.firstOrNull()?.markerElement ?: return@all false
        isSameMarker(marker, style)
      }
    }

    abstract fun isSameMarker(markerElement: PsiElement, style: MarkdownCustomCodeStyleSettings): Boolean

    abstract fun createMarkerText(index: Int, style: MarkdownCustomCodeStyleSettings): String

    open fun processListElement(originalChild: MarkdownListItem, index: Int, style: MarkdownCustomCodeStyleSettings): PsiElement {
      val marker = MarkdownPsiElementFactory.createListMarker(originalChild.project, createMarkerText(index, style))
      val originalMarker = originalChild.markerElement ?: return originalChild
      if (hasCheckbox(originalMarker)) {
        originalMarker.nextSibling?.delete()
      }
      originalMarker.replace(marker)
      return originalChild
    }

    override fun getActionUpdateThread(): ActionUpdateThread {
      return ActionUpdateThread.BGT
    }

    private fun replaceList(list: MarkdownList, style: MarkdownCustomCodeStyleSettings) {
      list.items.forEachIndexed { index, item ->
        processListElement(item, index, style)
      }
    }

    private fun createListFromText(project: Project, document: Document, caret: Caret, style: MarkdownCustomCodeStyleSettings) {
      val startLine = document.getLineNumber(caret.selectionStart)
      val endLine = document.getLineNumber(caret.selectionEnd)
      val text = document.charsSequence
      val lines = (startLine..endLine).asSequence().map {
        text.substring(document.getLineStartOffset(it), document.getLineEndOffset(it))
      }
      val list = MarkdownPsiElementFactory.createList(project, lines.asIterable()) { index -> createMarkerText(index, style) }
      document.replaceString(document.getLineStartOffset(startLine), document.getLineEndOffset(endLine), list.text)
    }

    companion object {
      private fun findList(file: PsiFile, document: Document, offset: Int): MarkdownList? {
        return file.getListItemAt(offset, document)?.list
      }

      private fun replaceListWithText(document: Document, list: MarkdownList, selectionStart: Int, selectionEnd: Int) {
        val lastSelectedOffset = if (selectionEnd > selectionStart) selectionEnd - 1 else selectionStart
        val selectedLines = document.getLineNumber(selectionStart)..document.getLineNumber(lastSelectedOffset)
        val rootList = generateSequence(list) { (it.parent as? MarkdownListItem)?.parent as? MarkdownList }.last()
        val quoteDepth = generateSequence(rootList.parent) { it.parent }.takeWhile { it !is PsiFile }.count { it is MarkdownBlockQuote }
        ListMarkerRemover(document, selectedLines, CodeStyle.getFacade(list.containingFile).tabSize, quoteDepth).removeMarkers(rootList)
      }
    }
  }

  companion object {
    private const val DEFAULT_BULLET = '*'
    private const val DEFAULT_DELIMITER = '.'
    private const val BULLETS = "*-+"

    private fun orderedMarkerText(index: Int, style: MarkdownCustomCodeStyleSettings): String {
      return "${index + 1}${style.orderedListMarker.delimiter ?: DEFAULT_DELIMITER}"
    }

    /**
     * Returns `true` for a bullet marker, and for a number marker with the delimiter of the code style.
     */
    private fun hasForcedDelimiter(markerElement: PsiElement, style: MarkdownCustomCodeStyleSettings): Boolean {
      val forcedDelimiter = style.orderedListMarker.delimiter ?: return true
      val marker = markerElement.text?.trim() ?: return false
      return marker.dropLast(1).toIntOrNull() == null || marker.last() == forcedDelimiter
    }

    private fun obtainMarkerText(markerElement: PsiElement): String? {
      return markerElement.text?.trim()?.trimEnd('.', ')')
    }

    private fun hasCheckbox(element: PsiElement): Boolean {
      return element.nextSibling?.hasType(MarkdownTokenTypes.CHECK_BOX) == true
    }
  }
}

/**
 * Removes the markers of the list items that have a selected line of their own.
 * The text of such an item joins the previous block, and its sublists move one level up.
 * The remaining items keep their markers.
 * An ordered list that continues after paragraph text gets new numbers from 1, because only number 1 can interrupt a paragraph.
 */
private class ListMarkerRemover(
  private val document: Document,
  private val selectedLines: IntRange,
  private val tabSize: Int,
  private val quoteDepth: Int,
) {
  private val replacements = mutableListOf<Replacement>()
  private val indentsToRemove = mutableMapOf<Int, Int>()

  fun removeMarkers(rootList: MarkdownList) {
    collectReplacements(rootList)
    applyReplacements()
  }

  private fun collectReplacements(list: MarkdownList) {
    var previousRemovedItem: MarkdownListItem? = null
    var isLeadingItem = true
    var nextNumber: Int? = null
    for (item in list.items) {
      if (isSelected(item)) {
        addMarkerRemoval(item)
        previousRemovedItem = item
      }
      else {
        if (isLeadingItem && previousRemovedItem != null && endsWithParagraph(previousRemovedItem)) {
          val number = (item.markerElement as? MarkdownListNumber)?.number
          if (number != null && number != 1) nextNumber = 1
        }
        if (nextNumber != null) {
          addRenumbering(item, nextNumber)
          nextNumber++
        }
        isLeadingItem = false
      }
      item.sublists.forEach(::collectReplacements)
    }
  }

  private fun applyReplacements() {
    for ((line, indent) in indentsToRemove) {
      indentRemoval(line, indent)?.let(replacements::add)
    }
    replacements.sortBy { it.range.startOffset }
    replacements.replaceSafelyIn(document)
  }

  private fun isSelected(item: MarkdownListItem): Boolean {
    val itemLines = lines(item)
    val sublistLines = item.sublists.map(::lines)
    val first = maxOf(itemLines.first, selectedLines.first)
    val last = minOf(itemLines.last, selectedLines.last)
    return (first..last).any { line -> sublistLines.none { line in it } }
  }

  private fun endsWithParagraph(item: MarkdownListItem): Boolean {
    val lastSubitem = item.sublists.lastOrNull()?.items?.lastOrNull() ?: return true
    return isSelected(lastSubitem) && endsWithParagraph(lastSubitem)
  }

  private fun lines(element: PsiElement): IntRange {
    val range = element.textRange
    return document.getLineNumber(range.startOffset)..document.getLineNumber(maxOf(range.startOffset, range.endOffset - 1))
  }

  private fun markerRange(marker: PsiElement): TextRange {
    val text = marker.text
    val start = marker.textRange.startOffset + text.length - text.trimStart().length
    return TextRange(start, start + text.trim().length)
  }

  private fun addMarkerRemoval(item: MarkdownListItem) {
    val marker = markerRange(item.markerElement ?: return)
    val text = document.charsSequence
    val lineEnd = document.getLineEndOffset(document.getLineNumber(marker.startOffset))
    val spacesEnd = skipSpaces(text, marker.endOffset, lineEnd)
    val spaces = spacesEnd - marker.endOffset
    val contentStart = if (spacesEnd == lineEnd || spaces > 4) minOf(marker.endOffset + 1, lineEnd) else spacesEnd
    val removedEnd = item.checkBox?.let { skipSpaces(text, it.textRange.endOffset, lineEnd) } ?: contentStart
    replacements.add(Replacement(TextRange(marker.startOffset, removedEnd), ""))

    val contentIndent = marker.length + if (spacesEnd == lineEnd || spaces > 4) 1 else spaces
    val itemLines = lines(item)
    for (line in itemLines.first + 1..itemLines.last) {
      indentsToRemove.merge(line, contentIndent, Int::plus)
    }
  }

  private fun addRenumbering(item: MarkdownListItem, number: Int) {
    val markerElement = item.markerElement as? MarkdownListNumber ?: return
    val marker = markerRange(markerElement)
    val newMarker = "$number${markerElement.delimiter}"
    replacements.add(Replacement(marker, newMarker + " ".repeat(maxOf(0, marker.length - newMarker.length))))
  }

  private fun indentRemoval(line: Int, indent: Int): Replacement? {
    val text = document.charsSequence
    val lineEnd = document.getLineEndOffset(line)
    var prefixEnd = document.getLineStartOffset(line)
    for (_ in 0 until quoteDepth) {
      val quoteMarker = skipSpaces(text, prefixEnd, lineEnd)
      if (quoteMarker >= lineEnd || text[quoteMarker] != '>') break
      prefixEnd = quoteMarker + 1
      if (prefixEnd < lineEnd && text[prefixEnd] in " \t") prefixEnd++
    }

    var offset = prefixEnd
    var columns = 0
    while (offset < lineEnd && columns < indent) {
      when (text[offset]) {
        ' ' -> columns++
        '\t' -> columns += tabSize - columns % tabSize
        else -> break
      }
      offset++
    }
    if (offset == prefixEnd) return null
    return Replacement(TextRange(prefixEnd, offset), " ".repeat(maxOf(0, columns - indent)))
  }

  private fun skipSpaces(text: CharSequence, start: Int, end: Int): Int {
    var offset = start
    while (offset < end && text[offset] in " \t") offset++
    return offset
  }
}
