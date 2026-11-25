// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions

import com.intellij.codeInsight.breadcrumbs.FileBreadcrumbsCollector
import com.intellij.ide.actions.RecentLocationsAction.getEmptyFileText
import com.intellij.ide.ui.UISettings
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.history.IdeDocumentHistory
import com.intellij.openapi.fileEditor.history.PlaceInfo
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.text.StringUtil
import com.intellij.util.DocumentUtil
import com.intellij.util.concurrency.SynchronizedClearableLazy
import org.jetbrains.annotations.Nls
import java.util.function.Function
import kotlin.math.max
import kotlin.math.min

internal class RecentLocationsDataModel(
  private val projects: List<Project>,
  private val placesSupplier: Function<Boolean, List<PlaceInfo>>?,
  private val placesRemover: ((List<PlaceInfo>) -> Unit)?,
) {
  private val navigationPlaces: SynchronizedClearableLazy<List<RecentLocationItem>> = calculateItems(false)

  private val changedPlaces: SynchronizedClearableLazy<List<RecentLocationItem>> = calculateItems(true)

  private val navigationPlacesBreadcrumbsMap: SynchronizedClearableLazy<Map<PlaceInfo, @Nls String>> = SynchronizedClearableLazy {
    collectBreadcrumbs(navigationPlaces.value)
  }

  private val changedPlacesBreadcrumbsMap: SynchronizedClearableLazy<Map<PlaceInfo, @Nls String>> = SynchronizedClearableLazy {
    collectBreadcrumbs(changedPlaces.value)
  }

  fun getPlaces(changed: Boolean): List<RecentLocationItem> {
    return if (changed) changedPlaces.value else navigationPlaces.value
  }

  fun getBreadcrumbsMap(changed: Boolean): Map<PlaceInfo, @Nls String> {
    return if (changed) changedPlacesBreadcrumbsMap.value else navigationPlacesBreadcrumbsMap.value
  }

  private fun collectBreadcrumbs(items: List<RecentLocationItem>): Map<PlaceInfo, @Nls String> {
    return items
      .asSequence()
      .associateBy(keySelector = { it.info }, valueTransform = { getBreadcrumbs(it.project, it.info) })
  }

  @Nls
  private fun getBreadcrumbs(project: Project, placeInfo: PlaceInfo): String {
    val rangeMarker = placeInfo.caretPosition
    val fileName = placeInfo.file.name
    if (rangeMarker == null) {
      return fileName
    }

    val collector = FileBreadcrumbsCollector.findBreadcrumbsCollector(project, placeInfo.file) ?: return fileName
    val crumbs = collector.computeCrumbs(placeInfo.file, rangeMarker.document, rangeMarker.startOffset, true)

    if (!crumbs.iterator().hasNext()) {
      return fileName
    }

    @NlsSafe
    val separator = " > "
    @NlsSafe
    val result = crumbs.joinToString(separator) { it.text }
    return result
  }

  private fun calculateItems(changed: Boolean): SynchronizedClearableLazy<List<RecentLocationItem>> {
    return SynchronizedClearableLazy {
      createPlaceLinePairs(changed)
    }
  }

  private fun createPlaceLinePairs(changed: Boolean): List<RecentLocationItem> {
    val result = arrayListOf<RecentLocationItem>()
    if (placesSupplier != null) {
      val project = projects.first()
      for (place in placesSupplier.apply(changed)) {
        result.add(newLocationItem(project, place) ?: continue)
      }
    }
    else {
      val maxPlaces = UISettings.getInstance().recentLocationsLimit
      // Each project has its own history, the newest place last. A place can have no timestamp, so the stable sort keeps
      // the order of a history for such places, and one history alone keeps its order.
      val places = projects.flatMap { project ->
        val projectPlaces = if (changed) IdeDocumentHistory.getInstance(project).changePlaces else IdeDocumentHistory.getInstance(project).backPlaces
        projectPlaces.asReversed().map { project to it }
      }.let { all -> if (projects.size == 1) all else all.sortedByDescending { (_, place) -> place.timeStamp } }
      for ((project, place) in places) {
        // each project opens and removes its own places, so the same place of two projects gives two items
        val history = IdeDocumentHistory.getInstance(project)
        if (result.none { it.project === project && history.isSame(place, it.info) }) {
          result.add(newLocationItem(project, place) ?: continue)
        }
        if (result.size >= maxPlaces) {
          break
        }
      }
    }
    return withProjectNames(result)
  }

  /** Gives a copy of [items] where each item has its [RecentLocationItem.namesProject]. */
  private fun withProjectNames(items: List<RecentLocationItem>): List<RecentLocationItem> {
    // the items of one project name no project
    if (projects.size == 1) return items
    val projectsByFileName = HashMap<String, MutableSet<Project>>()
    for (item in items) {
      projectsByFileName.getOrPut(item.info.file.name) { HashSet() }.add(item.project)
    }
    return items.map { it.copy(namesProject = projectsByFileName.getValue(it.info.file.name).size > 1) }
  }

  private fun newLocationItem(project: Project, place: PlaceInfo): RecentLocationItem? {
    val positionOffset = place.caretPosition
    if (positionOffset == null || !positionOffset.isValid) {
      return null
    }

    assert(positionOffset.startOffset == positionOffset.endOffset)

    val fileDocument = positionOffset.document
    val lineNumber = fileDocument.getLineNumber(positionOffset.startOffset)
    val ranges = getTrimmedRange(fileDocument, lineNumber)
    val documentText = ranges
      .joinToString("\n") { fileDocument.getText(it) }
      .ifEmpty { getEmptyFileText() }
    val linesShift = if (ranges.isNotEmpty()) fileDocument.getLineNumber(ranges[0].startOffset) else 0
    return RecentLocationItem(project, place, documentText, linesShift, ranges)
  }

  fun removeItems(isChanged: Boolean, items: List<RecentLocationItem>) {
    if (isChanged) {
      changedPlaces.drop()
      changedPlacesBreadcrumbsMap.drop()
    }
    else {
      navigationPlaces.drop()
      navigationPlacesBreadcrumbsMap.drop()
    }

    placesRemover?.let {
      it(items.map { it.info })
      return
    }

    for (item in items) {
      val ideDocumentHistory = IdeDocumentHistory.getInstance(item.project)
      val places = if (isChanged) ideDocumentHistory.changePlaces else ideDocumentHistory.backPlaces
      for (place in places.filter { ideDocumentHistory.isSame(it, item.info) }) {
        if (isChanged) {
          ideDocumentHistory.removeChangePlace(place)
        }
        else {
          ideDocumentHistory.removeBackPlace(place)
        }
      }
    }
  }

  private fun getTrimmedRange(document: Document, lineNumber: Int): Array<TextRange> {
    val range = getLinesRange(document, lineNumber)
    val text = document.getText(TextRange.create(range.startOffset, range.endOffset))

    val newLinesBefore = StringUtil.countNewLines(
      StringUtil.substringBefore(text, StringUtil.trimLeading(text))!!)
    val newLinesAfter = StringUtil.countNewLines(
      StringUtil.substringAfter(text, StringUtil.trimTrailing(text))!!)

    val firstLine = document.getLineNumber(range.startOffset)
    val firstLineAdjusted = firstLine + newLinesBefore

    val lastLine = document.getLineNumber(range.endOffset)
    val lastLineAdjusted = lastLine - newLinesAfter

    val result = Array(lastLineAdjusted - firstLineAdjusted + 1) {
      val startOffset = document.getLineStartOffset(firstLineAdjusted + it)
      val endOffset = document.getLineEndOffset(firstLineAdjusted + it)
      TextRange.create(startOffset, startOffset + min(endOffset - startOffset, 1000))
    }
    return result
  }

  private fun getLinesRange(document: Document, line: Int): TextRange {
    val lineCount = document.lineCount
    if (lineCount == 0) {
      return TextRange.EMPTY_RANGE
    }

    val beforeAfterLinesCount = Registry.intValue("recent.locations.lines.before.and.after", 2)

    val before = min(beforeAfterLinesCount, line)
    val after = min(beforeAfterLinesCount, lineCount - line)

    val linesBefore = before + beforeAfterLinesCount - after
    val linesAfter = after + beforeAfterLinesCount - before

    val startLine = max(line - linesBefore, 0)
    val endLine = min(line + linesAfter, lineCount - 1)

    val startOffset = document.getLineStartOffset(startLine)
    val endOffset = document.getLineEndOffset(endLine)

    return if (startOffset <= endOffset) {
      TextRange.create(startOffset, endOffset)
    }
    else {
      DocumentUtil.getLineTextRange(document, line)
    }
  }
}

internal data class RecentLocationItem(
  @JvmField val project: Project,
  @JvmField val info: PlaceInfo,
  @JvmField val text: String,
  @JvmField val linesShift: Int,
  @JvmField val ranges: Array<TextRange>,
  /**
   * True when another project of the list has an item of a file with the same name.
   * The row of the item then shows the name of [project].
   */
  @JvmField val namesProject: Boolean = false,
) {
  override fun equals(other: Any?): Boolean {
    if (other !is RecentLocationItem) {
      return false
    }

    return project == other.project &&
           info.file == other.info.file &&
           linesShift == other.linesShift &&
           text.length == other.text.length &&
           ranges.size == other.ranges.size
  }

  override fun hashCode(): Int {
    var result = project.hashCode()
    result = 31 * result + info.file.hashCode()
    result = 31 * result + linesShift
    result = 31 * result + text.length
    result = 31 * result + ranges.size
    return result
  }
}