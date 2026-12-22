// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.editor.livepreview

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.lang.ASTNode
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.SyntaxTraverser
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.TokenSet
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.PsiUtilCore
import com.intellij.util.text.CharArrayUtil
import org.intellij.plugins.markdown.MarkdownBundle
import org.intellij.plugins.markdown.editor.tables.TableUtils.hasGrid
import org.intellij.plugins.markdown.editor.tables.TableUtils
import org.intellij.plugins.markdown.editor.tables.TableUtils.separatorRow
import org.intellij.plugins.markdown.editor.fence.collectCodeSpanBackground
import org.intellij.plugins.markdown.injection.MarkdownCodeFenceUtils
import org.intellij.plugins.markdown.injection.aliases.CodeFenceLanguageGuesser
import org.intellij.plugins.markdown.lang.MarkdownElementTypes
import org.intellij.plugins.markdown.lang.MarkdownTokenTypeSets
import org.intellij.plugins.markdown.lang.MarkdownTokenTypes
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownAlertTitle
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownCodeFence
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownCodeSpan
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownFile
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownHeader
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownImage
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownInlineLink
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownListItem
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownTable
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownTableSeparatorRow
import org.intellij.plugins.markdown.lang.psi.util.LinkDefinitions
import org.intellij.plugins.markdown.ui.preview.MarkdownPreviewPathResolver
import org.intellij.plugins.markdown.util.isFootnoteContinuationBlock
import org.jetbrains.annotations.ApiStatus

/**
 * Elements we report specs for but never look inside.
 */
private val NoDescendTypes: Set<IElementType> = setOf(
  MarkdownElementTypes.CODE_FENCE,
  MarkdownElementTypes.CODE_BLOCK,
  MarkdownElementTypes.CODE_SPAN,
  MarkdownElementTypes.HTML_BLOCK,
  MarkdownElementTypes.IMAGE,
  MarkdownElementTypes.LINK_DESTINATION,
  MarkdownElementTypes.AUTOLINK,
)

/**
 * The leaf autolink tokens, which the parser does not wrap in an element of their own.
 *
 * `<name@example.org>` is parsed flat - the brackets are siblings of the address rather than a wrapper - and
 * a bare GFM autolink has no brackets at all, so [toAutolinkSpecs] tells them apart by
 * looking for the sibling brackets.
 */
private val LeafAutolinkTypes: Set<IElementType> = setOf(
  MarkdownTokenTypes.AUTOLINK,
  MarkdownTokenTypes.EMAIL_AUTOLINK,
  MarkdownTokenTypes.GFM_AUTOLINK,
)

private val HeadingLinkTypes: TokenSet = TokenSet.orSet(
  MarkdownTokenTypeSets.LINKS,
  MarkdownTokenTypeSets.REFERENCE_LINK_SET,
  TokenSet.create(MarkdownElementTypes.IMAGE),
)

private val CodeFontTokenTypes: TokenSet = TokenSet.create(
  MarkdownTokenTypes.CODE_FENCE_START,
  MarkdownTokenTypes.FENCE_LANG,
  MarkdownTokenTypes.CODE_FENCE_CONTENT,
  MarkdownTokenTypes.CODE_FENCE_END,
  MarkdownTokenTypes.CODE_LINE,
)

private const val BULLET_PLACEHOLDERS = "•◦▪"

/**
 * The live-preview spec set for [file] in [editor], sorted by element start offset.
 *
 * Collects the markup to hide, the lines of list items and the code for the code font.
 * Skips the subtrees named in [NoDescendTypes], and the elements that [configuration] prohibits.
 */
@ApiStatus.Internal
fun computeLivePreviewSpecs(file: PsiFile, editor: Editor, configuration: MarkdownLivePreviewConfiguration): MarkdownLivePreviewSpecSet {
  val lines by lazy { LineIndex(file.viewProvider.contents, editor.document) }
  val elements = SyntaxTraverser.psiTraverser(file)
    .expand { PsiUtilCore.getElementType(it) !in NoDescendTypes }
    .asSequence()
    .flatMap {
      when (PsiUtilCore.getElementType(it)) {
        MarkdownElementTypes.BLOCK_QUOTE ->
          if (configuration.isProhibited(MarkdownLivePreviewConfiguration.BLOCK_QUOTES)) emptyList()
          else lines.blockQuoteSpecs(it.textRange)
        MarkdownElementTypes.ALERT ->
          if (configuration.isProhibited(MarkdownLivePreviewConfiguration.BLOCK_QUOTES)) emptyList()
          else lines.blockQuoteSpecs(it.textRange, it.alertType())
        MarkdownElementTypes.LIST_ITEM -> lines.listIndentSpecs(it)
        MarkdownElementTypes.TABLE ->
          if (configuration.isProhibited(MarkdownLivePreviewConfiguration.TABLES)) emptyList()
          else listOfNotNull((it as? MarkdownTable)?.toTableSpec(editor))
        MarkdownElementTypes.CODE_SPAN, MarkdownElementTypes.CODE_BLOCK ->
          listOfNotNull(it.toDecorationSpecs(editor, configuration), it.toCodeFontSpec())
        MarkdownElementTypes.CODE_FENCE ->
          listOfNotNull(it.toDecorationSpecs(editor, configuration), it.toCodeFontSpec()) + it.toFenceSpecs()
        MarkdownElementTypes.HTML_BLOCK, MarkdownTokenTypes.HTML_TAG ->
          listOfNotNull(it.toHtmlCommentSpec()) +
          if (configuration.isProhibited(MarkdownLivePreviewConfiguration.IMAGES) || it.isInsideTable() || it.isInsideHeader()) emptyList()
          else MarkdownLivePreviewImageSpecProvider.EP_NAME.extensionList.flatMap { provider -> provider.getImageSpecs(it, editor) }
        else -> listOfNotNull(it.toDecorationSpecs(editor, configuration))
      }
    }
    .sortedWith(compareBy({ it.range.startOffset }, { it.range.endOffset }))
    .toList()
  val version = MarkdownLivePreviewDocumentVersion.capture(editor.document, file.project)
  return MarkdownLivePreviewSpecSet(version, elements)
}

private fun MarkdownLivePreviewConfiguration.isProhibited(element: String): Boolean = element in prohibited

private fun MarkdownLivePreviewConfiguration.isEnabled(element: String): Boolean = !isProhibited(element)

private fun PsiElement.toDecorationSpecs(editor: Editor, configuration: MarkdownLivePreviewConfiguration): MarkdownLivePreviewSpec? {
  return when (PsiUtilCore.getElementType(this)) {
    // One `*` or `_` is one EMPH token, so `**bold**` has two of them on each side, and the token type is
    // shared by emphasis and strong. A nested emphasis element is a composite of a different type, so it
    // never gets mistaken for a delimiter.
    MarkdownElementTypes.STRONG, MarkdownElementTypes.EMPH -> delimiterConceals(MarkdownTokenTypes.EMPH)
    MarkdownElementTypes.STRIKETHROUGH -> delimiterConceals(MarkdownTokenTypes.TILDE)
    MarkdownElementTypes.HIGHLIGHT -> delimiterConceals(MarkdownTokenTypes.EQUALS)
    MarkdownElementTypes.CODE_SPAN -> delimiterConceals(MarkdownTokenTypes.BACKTICK)
    MarkdownElementTypes.INLINE_LINK -> toInlineLinkSpecs()
    MarkdownElementTypes.FULL_REFERENCE_LINK, MarkdownElementTypes.SHORT_REFERENCE_LINK -> toReferenceLinkSpecs()
    MarkdownElementTypes.IMAGE ->
      if (configuration.isProhibited(MarkdownLivePreviewConfiguration.IMAGES) || isInsideTable()) null else toImageSpec(editor)
    MarkdownElementTypes.CODE_FENCE -> (this as? MarkdownCodeFence)?.toCodeFenceSpec(configuration)
    // `<https://example.org>` becomes a composite holding the brackets, while `<name@example.org>` stays
    // flat and keeps them as siblings, so the two forms need different lookups.
    MarkdownElementTypes.AUTOLINK -> toAutolinkSpecs()
    in LeafAutolinkTypes -> toAutolinkSpecs()
    in MarkdownTokenTypeSets.HEADERS -> (this as? MarkdownHeader)?.toHeadingSpec(editor, configuration)
    MarkdownTokenTypes.LIST_BULLET -> toBulletSpec()
    MarkdownTokenTypes.CHECK_BOX -> toTaskCheckboxSpec()
    MarkdownTokenTypes.HORIZONTAL_RULE -> toHorizontalRuleSpec()
    MarkdownElementTypes.FRONT_MATTER_HEADER_DELIMITER -> toFrontMatterDelimiterSpec()
    MarkdownTokenTypes.SETEXT_1, MarkdownTokenTypes.SETEXT_2 ->
      if (configuration.isProhibited(MarkdownLivePreviewConfiguration.HEADINGS)) null else toSetextUnderlineSpec()
    MarkdownTokenTypes.ALERT_TITLE ->
      if (configuration.isProhibited(MarkdownLivePreviewConfiguration.BLOCK_QUOTES)) null else toAlertTitleSpec()
    else -> null
  }
}

/** Indexes the lines of the document once and creates the specs that depend on the line layout */
private class LineIndex(private val source: CharSequence, private val document: Document) {
  /** The offset of the first non-blank character of each line, or -1 for a blank line. */
  private val contentStarts = IntArray(document.lineCount)
  private val markersByLine = HashMap<Int, List<Int>>()
  private val markersByDepth = mutableListOf<MutableList<MarkdownLivePreviewRange>>()
  /** The run of markers on the line of each marker, keyed by the marker offset. */
  private val markerRuns = HashMap<Int, MarkdownLivePreviewRange>()
  private val quoteEnds = ArrayDeque<Int>()

  init {
    for (line in 0 until document.lineCount) {
      val lineStart = document.getLineStartOffset(line)
      val lineEnd = document.getLineEndOffset(line)
      val contentStart = CharArrayUtil.shiftForward(source, lineStart, lineEnd, " \t")
      contentStarts[line] = if (contentStart < lineEnd) contentStart else -1
      val markers = source.blockQuoteMarkerOffsets(contentStart, lineEnd)
      if (markers.isEmpty()) continue
      markersByLine[line] = markers
      for ([depth, offset] in markers.withIndex()) {
        if (depth == markersByDepth.size) markersByDepth.add(mutableListOf())
        markersByDepth[depth].add(MarkdownLivePreviewRange(offset, offset + 1))
      }
      indexRuns(markers)
    }
  }

  /** Splits the markers of one line into runs. Only spaces and tabs separate the markers of a run. */
  private fun indexRuns(markers: List<Int>) {
    var runStart = 0
    for ([index, offset] in markers.withIndex()) {
      val next = markers.getOrNull(index + 1)
      if (next != null && (offset + 1 until next).all { source[it] in " \t" }) continue
      val run = MarkdownLivePreviewRange(markers[runStart], offset + 1)
      for (marker in markers.subList(runStart, index + 1)) markerRuns[marker] = run
      runStart = index + 1
    }
  }

  /** One spec per marker of the blockquote, in PSI traversal order. An alert with an [alertType] also gets its padding spec. */
  fun blockQuoteSpecs(blockQuoteRange: TextRange, alertType: MarkdownLivePreviewSpec.AlertType? = null): List<MarkdownLivePreviewSpec> {
    while (quoteEnds.isNotEmpty() && quoteEnds.last() <= blockQuoteRange.startOffset) quoteEnds.removeLast()
    quoteEnds.addLast(blockQuoteRange.endOffset)

    val firstLine = document.getLineNumber(blockQuoteRange.startOffset)
    val firstLineMarkers = markersByLine[firstLine] ?: return emptyList()
    val firstMarkerIndex = firstLineMarkers.binarySearch(blockQuoteRange.startOffset).let { if (it < 0) -it - 1 else it }
    if (firstMarkerIndex == firstLineMarkers.size) return emptyList()

    val markers = markersByDepth.getOrNull(maxOf(firstMarkerIndex, quoteEnds.size - 1)) ?: return emptyList()
    val start = markers.firstAtOrAfter(blockQuoteRange.startOffset)
    val end = markers.firstAtOrAfter(blockQuoteRange.endOffset)
    val quoteMarkers = markers.subList(start, end)
    val specs = quoteMarkers.mapIndexed { index, marker ->
      val next = quoteMarkers.getOrNull(index + 1)
      val ruleEnd =
        if (next != null) document.getLineStartOffset(document.getLineNumber(next.startOffset))
        else document.getLineEndOffset(document.getLineNumber(marker.startOffset))
      MarkdownLivePreviewSpec.BlockQuote(
        range = markerRuns.getValue(marker.startOffset),
        markerRange = marker,
        ruleRange = MarkdownLivePreviewRange(marker.startOffset, ruleEnd),
        alertType = alertType,
      )
    }
    if (alertType == null || quoteMarkers.isEmpty()) return specs
    val padding = MarkdownLivePreviewRange(quoteMarkers.first().startOffset, quoteMarkers.last().endOffset)
    return specs + MarkdownLivePreviewSpec.AlertPadding(padding)
  }

  private fun List<MarkdownLivePreviewRange>.firstAtOrAfter(offset: Int): Int {
    val index = binarySearchBy(offset) { it.startOffset }
    return if (index < 0) -index - 1 else index
  }

  /**
   * One spec per line of a list [item], for the lines whose first non-blank character is in [item].
   * A line whose content starts in a nested item gets its spec from that item.
   * A line with no indent gets a spec only when the marker of [item] starts the line.
   * An inlay before a non-blank character is not part of the soft-wrap indent.
   * The soft-wrap painter of live preview gives the wrap indent of a marker line instead.
   * So a lazy continuation line, and a line that starts with the `>` of a top-level blockquote, keep the source indent.
   */
  fun listIndentSpecs(item: PsiElement): List<MarkdownLivePreviewSpec.ListIndent> {
    val depth = item.listItemDepth()
    val range = item.textRange
    val file = item.containingFile
    val firstLine = document.getLineNumber(range.startOffset)
    val lastLine = document.getLineNumber(maxOf(range.startOffset, range.endOffset - 1))
    return (firstLine..lastLine).mapNotNull { line ->
      val lineStart = document.getLineStartOffset(line)
      val contentStart = contentStarts[line]
      if (contentStart < lineStart) return@mapNotNull null
      if (contentStart == lineStart && contentStart != range.startOffset) return@mapNotNull null
      if (PsiTreeUtil.getParentOfType(file.findElementAt(contentStart), MarkdownListItem::class.java) != item) return@mapNotNull null
      MarkdownLivePreviewSpec.ListIndent(MarkdownLivePreviewRange(lineStart, lineStart), depth)
    }
  }
}

/** The number of list items that hold this element, counting the element itself when it is a list item. */
private fun PsiElement.listItemDepth(): Int =
  generateSequence(this) { it.parent }.count { PsiUtilCore.getElementType(it) == MarkdownElementTypes.LIST_ITEM }

private fun CharSequence.blockQuoteMarkerOffsets(lineStart: Int, lineEnd: Int): List<Int> =
  buildList {
    var offset = lineStart
    while (offset < lineEnd) {
      while (offset < lineEnd && this@blockQuoteMarkerOffsets[offset] in " \t") offset++
      when {
        offset >= lineEnd -> break
        this@blockQuoteMarkerOffsets[offset] == '>' -> {
          add(offset)
          offset++
          if (offset < lineEnd && this@blockQuoteMarkerOffsets[offset] in " \t") offset++
        }
        else -> {
          val markerEnd = MarkdownLivePreviewUtils.getListMarkerEnd(this@blockQuoteMarkerOffsets, offset, lineEnd)
          if (markerEnd == offset || markerEnd == lineEnd) break
          offset = this@blockQuoteMarkerOffsets.taskCheckboxEnd(markerEnd, lineEnd)
        }
      }
    }
  }

/** Skips the task checkbox after a list marker, so that a blockquote after `- [ ]` keeps its marker. */
private fun CharSequence.taskCheckboxEnd(offset: Int, lineEnd: Int): Int {
  var cursor = offset
  while (cursor < lineEnd && this[cursor] in " \t") cursor++
  return if (cursor + 3 < lineEnd && MarkdownLivePreviewUtils.isCheckbox(this, cursor) && this[cursor + 3] in " \t") cursor + 3 else offset
}

private fun PsiElement.alertType(): MarkdownLivePreviewSpec.AlertType? =
  (node.findChildByType(MarkdownTokenTypes.ALERT_TITLE)?.psi as? MarkdownAlertTitle)?.getType()?.toSpecType()

private fun MarkdownAlertTitle.AlertType.toSpecType(): MarkdownLivePreviewSpec.AlertType = when (this) {
  MarkdownAlertTitle.AlertType.NOTE -> MarkdownLivePreviewSpec.AlertType.NOTE
  MarkdownAlertTitle.AlertType.TIP -> MarkdownLivePreviewSpec.AlertType.TIP
  MarkdownAlertTitle.AlertType.IMPORTANT -> MarkdownLivePreviewSpec.AlertType.IMPORTANT
  MarkdownAlertTitle.AlertType.WARNING -> MarkdownLivePreviewSpec.AlertType.WARNING
  MarkdownAlertTitle.AlertType.CAUTION -> MarkdownLivePreviewSpec.AlertType.CAUTION
}

/** Replaces `[!NOTE]` with the icon and the label of the alert type. A title of an unknown type keeps its source. */
private fun PsiElement.toAlertTitleSpec(): MarkdownLivePreviewSpec.AlertTitle? {
  val type = (this as? MarkdownAlertTitle)?.getType() ?: return null
  return MarkdownLivePreviewSpec.AlertTitle(textRange.toMarkdownLivePreviewRange(), type.toSpecType())
}

/**
 * The grid of a table that [hasGrid], or null when live preview paints no grid for this table.
 * The separator row must follow the header row at once, so that its fold joins the two lines.
 */
internal fun MarkdownTable.toTableSpec(editor: Editor): MarkdownLivePreviewSpec.Table? {
  if (!hasGrid(editor)) return null
  val document = editor.document
  val separator = separatorRow ?: return null
  val text = document.immutableCharSequence
  val rowElements = (getRows(true) + separator).sortedBy { it.textRange.startOffset }
  val rows = rowElements.map { row ->
    val borders = TableUtils.findBorderOffsets(row, text) ?: return null
    val kind = when {
      row is MarkdownTableSeparatorRow -> MarkdownLivePreviewSpec.TableRowKind.SEPARATOR
      PsiUtilCore.getElementType(row) == MarkdownElementTypes.TABLE_HEADER -> MarkdownLivePreviewSpec.TableRowKind.HEADER
      else -> MarkdownLivePreviewSpec.TableRowKind.BODY
    }
    MarkdownLivePreviewSpec.TableRow(MarkdownLivePreviewRange(borders.first(), borders.last() + 1), borders.toList(), kind)
  }
  val header = rows.getOrNull(0)?.takeIf { it.kind == MarkdownLivePreviewSpec.TableRowKind.HEADER } ?: return null
  val separatorRow = rows.getOrNull(1)?.takeIf { it.kind == MarkdownLivePreviewSpec.TableRowKind.SEPARATOR } ?: return null
  val headerLine = document.getLineNumber(header.range.startOffset)
  val separatorLine = document.getLineNumber(separatorRow.range.startOffset)
  if (separatorLine != headerLine + 1) return null
  val separatorFold = MarkdownLivePreviewRange(document.getLineEndOffset(headerLine), document.getLineEndOffset(separatorLine))
  return MarkdownLivePreviewSpec.Table(range = separatorFold, separatorFold = separatorFold, rows = rows)
}

private fun PsiElement.isInsideTable(): Boolean = PsiTreeUtil.getParentOfType(this, MarkdownTable::class.java) != null

private fun PsiElement.isInsideHeader(): Boolean = PsiTreeUtil.getParentOfType(this, MarkdownHeader::class.java) != null

private fun MarkdownHeader.toHeadingSpec(
  editor: Editor,
  configuration: MarkdownLivePreviewConfiguration,
): MarkdownLivePreviewSpec.Heading? {
  val content = contentElement
  if (content == null || configuration.isProhibited(MarkdownLivePreviewConfiguration.HEADINGS)) return null
  if (!isTopLevelOrQuoted(configuration.isEnabled(MarkdownLivePreviewConfiguration.BLOCK_QUOTES))) return null
  return MarkdownLivePreviewSpec.Heading(logicalLineRange(editor).toMarkdownLivePreviewRange(), level, linkRanges(content))
}

/**
 * Gives the ranges of the outermost links in [content]: inline links, reference links, autolinks and images.
 */
private fun linkRanges(content: PsiElement): List<MarkdownLivePreviewRange> {
  return SyntaxTraverser.psiTraverser(content)
    .expand { PsiUtilCore.getElementType(it) !in HeadingLinkTypes }
    .filter { PsiUtilCore.getElementType(it) in HeadingLinkTypes }
    .map { it.linkRange().toMarkdownLivePreviewRange() }
    .toList()
}

/**
 * Gives the range of this link with its markup. A flat autolink, such as `<name@example.org>`, takes its sibling brackets.
 */
private fun PsiElement.linkRange(): TextRange {
  if (PsiUtilCore.getElementType(this) in LeafAutolinkTypes) {
    val conceal = toAutolinkSpecs()
    if (conceal != null) {
      return conceal.range.toTextRange()
    }
  }
  return textRange
}

private fun PsiElement.isTopLevelOrQuoted(quotes: Boolean): Boolean =
  generateSequence(parent) { it.parent }
    .takeWhile { it !is MarkdownFile }
    .all { quotes && PsiUtilCore.getElementType(it) == MarkdownElementTypes.BLOCK_QUOTE }

private fun PsiElement.toImageSpec(editor: Editor): MarkdownLivePreviewSpec.Image? {
  val image = this as? MarkdownImage ?: return null
  val link = image.exclamationMark?.nextSibling ?: return null
  val linkDestination = image.linkDestination ?: LinkDefinitions.findFor(link)?.linkDestination ?: return null
  return image.toLivePreviewImageSpec(editor, linkDestination.text.markdownDestination(), image.collectLinkDescriptionText().orEmpty())
}

/** The image spec of this element, or null when live preview does not show an image from [destination]. */
@ApiStatus.Internal
fun PsiElement.toLivePreviewImageSpec(editor: Editor, destination: String, altText: String): MarkdownLivePreviewSpec.Image? {
  val isBrowserOwned = MarkdownPreviewPathResolver.isBrowserOwned(destination)
  if (!destination.isLocalDestination() && !isBrowserOwned) return null
  val range = wholeLineRange() ?: textRange
  val placeholderText = StringUtil.collapseWhiteSpace(altText).ifEmpty { MarkdownBundle.message("markdown.live.preview.image.placeholder") }
  val spec = MarkdownLivePreviewSpec.Image(range.toMarkdownLivePreviewRange(), destination, placeholderText, isBrowserOwned)
  if (!editor.isProjectTrusted()) return spec.copy(failure = MarkdownLivePreviewSpec.ImageFailure.UNTRUSTED)
  val loaded = editor.getOrCreateMarkdownLivePreviewImageManager().findImage(destination) ?: return spec
  return spec.copy(source = loaded.source, failure = loaded.failure)
}

private fun MarkdownCodeFence.toCodeFenceSpec(configuration: MarkdownLivePreviewConfiguration): MarkdownLivePreviewSpec.CodeFence? {
  val language = fenceLanguage ?: return null
  if (configuration.isProhibited(language) || node.findChildByType(MarkdownTokenTypes.CODE_FENCE_END) == null) return null
  val source = MarkdownCodeFence.obtainFenceContent(this, withWhitespaces = false)?.joinToString("") { it.text } ?: return null
  return MarkdownLivePreviewSpec.CodeFence(textRange.toMarkdownLivePreviewRange(), language, source)
}

private fun PsiElement.toCodeFontSpec(): MarkdownLivePreviewSpec.CodeFont? {
  val codeRanges = when {
    this is MarkdownCodeSpan -> listOfNotNull(collectCodeSpanBackground(this))
    PsiUtilCore.getElementType(this) == MarkdownElementTypes.CODE_BLOCK && isFootnoteContinuationBlock(this) -> emptyList()
    else -> node.getChildren(CodeFontTokenTypes).map { codeFontRange(it) }
  }
  if (codeRanges.isEmpty()) return null
  return MarkdownLivePreviewSpec.CodeFont(textRange.toMarkdownLivePreviewRange(), codeRanges.map { it.toMarkdownLivePreviewRange() })
}

/** Conceals the markers of a code fence and lays out a closed fence. */
private fun PsiElement.toFenceSpecs(): List<MarkdownLivePreviewSpec> {
  val opening = node.findChildByType(MarkdownTokenTypes.CODE_FENCE_START) ?: return emptyList()
  val marker = fenceMarkerRange(opening)
  // The language stays visible as the header of the block. The attributes after the language stay concealed.
  val info = node.findChildByType(MarkdownTokenTypes.FENCE_LANG)
  val language = info?.let(::fenceLanguageRange)
  // The concealed marker ends at the language, so the space in "``` bash" does not shift the language.
  val openingMarker = if (language == null) marker else TextRange(marker.startOffset, language.startOffset)
  val attributes = if (info == null || language == null) TextRange.EMPTY_RANGE else TextRange(language.endOffset, info.textRange.endOffset)
  val closing = node.findChildByType(MarkdownTokenTypes.CODE_FENCE_END) ?: return listOfNotNull(inlineConceal(openingMarker, attributes))
  val codeStarts = node.getChildren(TokenSet.create(MarkdownTokenTypes.CODE_FENCE_CONTENT)).map { it.startOffset }
  return listOfNotNull(
    MarkdownLivePreviewSpec.CodeFenceLayout(textRange.toMarkdownLivePreviewRange(), openingMarker.toMarkdownLivePreviewRange(), codeStarts),
    inlineConceal(attributes, fenceMarkerRange(closing)),
  )
}

/** The language of the info string of a fence. The info token can start with the spaces after the marker. */
private fun fenceLanguageRange(info: ASTNode): TextRange {
  val text = info.text
  val start = info.startOffset + text.length - text.trimStart().length
  return TextRange(start, start + CodeFenceLanguageGuesser.languageOf(text).length)
}

private fun codeFontRange(token: ASTNode): TextRange {
  if (token.elementType != MarkdownTokenTypes.CODE_FENCE_END) return token.textRange
  val fence = token.treeParent.psi as? MarkdownCodeFence ?: return token.textRange
  if (MarkdownCodeFenceUtils.getOpeningIndent(fence).isNotEmpty()) return token.textRange
  return fenceMarkerRange(token)
}

private fun fenceMarkerRange(token: ASTNode): TextRange {
  if (token.elementType != MarkdownTokenTypes.CODE_FENCE_START && token.elementType != MarkdownTokenTypes.CODE_FENCE_END) {
    return token.textRange
  }
  val markerStart = token.text.indexOfFirst { it == '`' || it == '~' }
  if (markerStart <= 0) return token.textRange
  return TextRange(token.startOffset + markerStart, token.textRange.endOffset)
}

/** Paints the `===` or `---` line under a Setext heading as a horizontal rule. */
private fun PsiElement.toSetextUnderlineSpec(): MarkdownLivePreviewSpec.HorizontalRule? {
  return if (parent is MarkdownHeader) toHorizontalRuleSpec() else null
}

private fun PsiElement.toHorizontalRuleSpec(): MarkdownLivePreviewSpec.HorizontalRule {
  return MarkdownLivePreviewSpec.HorizontalRule((wholeLineRange() ?: textRange).toMarkdownLivePreviewRange())
}

private fun PsiElement.toFrontMatterDelimiterSpec(): MarkdownLivePreviewSpec? {
  return if (text.trimEnd().all { it == '-' }) toHorizontalRuleSpec() else null
}

private fun PsiElement.wholeLineRange(): TextRange? {
  var start = textRange.startOffset
  var previous = PsiTreeUtil.prevLeaf(this, true)
  while (previous != null) {
    val text = previous.text
    val lineBreak = maxOf(text.lastIndexOf('\n'), text.lastIndexOf('\r'))
    if (lineBreak >= 0) {
      if (!text.isBlank(lineBreak + 1, text.length)) return null
      start = previous.textRange.startOffset + lineBreak + 1
      break
    }
    if (!text.isBlank(0, text.length)) return null
    start = previous.textRange.startOffset
    previous = PsiTreeUtil.prevLeaf(previous, true)
  }

  var end = textRange.endOffset
  var next = PsiTreeUtil.nextLeaf(this, true)
  while (next != null) {
    val text = next.text
    val lineBreak = text.firstLineBreak()
    if (lineBreak >= 0) {
      if (!text.isBlank(0, lineBreak)) return null
      end = next.textRange.startOffset + lineBreak
      break
    }
    if (!text.isBlank(0, text.length)) return null
    end = next.textRange.endOffset
    next = PsiTreeUtil.nextLeaf(next, true)
  }
  return TextRange(start, end)
}

private fun PsiElement.toBulletSpec(): MarkdownLivePreviewSpec.Bullet? {
  val listItem = parent ?: return null
  if (PsiUtilCore.getElementType(listItem) != MarkdownElementTypes.LIST_ITEM) return null
  if (PsiUtilCore.getElementType(listItem.parent) != MarkdownElementTypes.UNORDERED_LIST ||
      PsiUtilCore.getElementType(nextSibling) == MarkdownTokenTypes.CHECK_BOX) {
    return null
  }
  val markerOffset = text.indexOfFirst { it in "-*+" }
  if (markerOffset < 0) return null
  val depth = listItem.listItemDepth()
  val markerStart = textRange.startOffset + markerOffset
  return MarkdownLivePreviewSpec.Bullet(
    range = MarkdownLivePreviewRange(markerStart, markerStart + 1),
    placeholderText = BULLET_PLACEHOLDERS[(depth - 1) % BULLET_PLACEHOLDERS.length].toString(),
  )
}

private fun PsiElement.logicalLineRange(editor: Editor): TextRange {
  val document = editor.document
  val line = document.getLineNumber(textRange.startOffset)
  return TextRange(document.getLineStartOffset(line), document.getLineEndOffset(line))
}

private fun PsiElement.toTaskCheckboxSpec(): MarkdownLivePreviewSpec.TaskCheckbox? {
  val item = parent as? MarkdownListItem ?: return null
  if (item.checkBox != this) return null
  val text = text
  if (text.length < 3 || !MarkdownLivePreviewUtils.isCheckbox(text, 0)) return null
  val checkboxRange = TextRange(textRange.startOffset, textRange.startOffset + 3)
  val marker = item.markerElement ?: return null
  val concealStart = if (PsiUtilCore.getElementType(item.parent) == MarkdownElementTypes.UNORDERED_LIST) {
    val markerOffset = marker.text.indexOfFirst { it in "-*+" }
    if (markerOffset < 0) return null
    marker.textRange.startOffset + markerOffset
  }
  else checkboxRange.startOffset
  return MarkdownLivePreviewSpec.TaskCheckbox(
    range = MarkdownLivePreviewRange(concealStart, checkboxRange.endOffset),
    checked = text[1] != ' ',
  )
}

/** Hides the runs of [delimiter] that open and close this element, as in `**bold**` or `` `code` ``. */
private fun PsiElement.delimiterConceals(delimiter: IElementType): MarkdownLivePreviewSpec.Conceal? {
  val children = childList()
  val leading = children.takeWhile { PsiUtilCore.getElementType(it) == delimiter }
  val trailing = children.takeLastWhile { PsiUtilCore.getElementType(it) == delimiter }
  if (leading.isEmpty() || trailing.isEmpty()) return null
  // The element is malformed or empty, and the two runs are the same tokens.
  if (leading.last().textRange.endOffset > trailing.first().textRange.startOffset) return null
  return inlineConceal(
    TextRange(leading.first().textRange.startOffset, leading.last().textRange.endOffset),
    TextRange(trailing.first().textRange.startOffset, trailing.last().textRange.endOffset),
  )
}

/** Hides `[` and `](destination)` of `[title](destination)`, leaving the title as plain text. */
private fun PsiElement.toInlineLinkSpecs(): MarkdownLivePreviewSpec.Conceal? {
  val linkText = childList().firstOrNull { PsiUtilCore.getElementType(it) == MarkdownElementTypes.LINK_TEXT } ?: return null
  val textChildren = linkText.childList()
  val openBracket = textChildren.firstOrNull() ?: return null
  if (PsiUtilCore.getElementType(openBracket) != MarkdownTokenTypes.LBRACKET) return null
  val closeBracket = textChildren.lastOrNull() ?: return null
  if (PsiUtilCore.getElementType(closeBracket) != MarkdownTokenTypes.RBRACKET) return null
  val end = textRange.endOffset
  // An empty title, or a link whose destination part is missing, has nothing worth hiding.
  if (closeBracket.textRange.startOffset <= openBracket.textRange.endOffset || end <= closeBracket.textRange.startOffset) {
    return null
  }
  val destination = if (isInsideTable()) (this as? MarkdownInlineLink)?.linkDestination?.text?.markdownDestination() else null
  return inlineConceal(openBracket.textRange, TextRange(closeBracket.textRange.startOffset, end), linkDestination = destination)
}

/** Hides the markup of a full, collapsed, or shortcut reference link. */
private fun PsiElement.toReferenceLinkSpecs(): MarkdownLivePreviewSpec.Conceal? {
  val children = childList()
  val linkText = children.firstOrNull { PsiUtilCore.getElementType(it) == MarkdownElementTypes.LINK_TEXT }
  val linkLabel = children.firstOrNull { PsiUtilCore.getElementType(it) == MarkdownElementTypes.LINK_LABEL } ?: return null
  val visiblePart = linkText ?: linkLabel
  val visibleChildren = visiblePart.childList()
  val openBracket = visibleChildren.firstOrNull() ?: return null
  if (PsiUtilCore.getElementType(openBracket) != MarkdownTokenTypes.LBRACKET) return null
  val closeBracket = visibleChildren.lastOrNull() ?: return null
  if (PsiUtilCore.getElementType(closeBracket) != MarkdownTokenTypes.RBRACKET) return null
  if (closeBracket.textRange.startOffset <= openBracket.textRange.endOffset) return null

  val end = if (linkText == null && children.size == 1) closeBracket.textRange.endOffset else textRange.endOffset
  if (end <= closeBracket.textRange.startOffset) return null
  val destination = if (isInsideTable()) LinkDefinitions.findFor(this)?.linkDestination?.text?.markdownDestination() else null
  return inlineConceal(openBracket.textRange, TextRange(closeBracket.textRange.startOffset, end), linkDestination = destination)
}

/** Hides the angle brackets of wrapped and flat autolinks. */
private fun PsiElement.toAutolinkSpecs(): MarkdownLivePreviewSpec.Conceal? {
  val range = textRange
  val text = text
  if (range.length >= 2 && text.startsWith('<') && text.endsWith('>')) {
    return inlineConceal(
      TextRange(range.startOffset, range.startOffset + 1),
      TextRange(range.endOffset - 1, range.endOffset),
      linkDestination = if (isInsideTable()) text.markdownDestination() else null,
    )
  }
  val openBracket = prevSibling ?: return null
  if (PsiUtilCore.getElementType(openBracket) != MarkdownTokenTypes.LT) return null
  val closeBracket = nextSibling ?: return null
  if (PsiUtilCore.getElementType(closeBracket) != MarkdownTokenTypes.GT) return null
  return MarkdownLivePreviewSpec.Conceal(
    range = TextRange(openBracket.textRange.startOffset, closeBracket.textRange.endOffset).toMarkdownLivePreviewRange(),
    conceals = listOf(openBracket.textRange, closeBracket.textRange).map { it.toMarkdownLivePreviewRange() },
    linkDestination = when {
      !isInsideTable() -> null
      PsiUtilCore.getElementType(this) == MarkdownTokenTypes.EMAIL_AUTOLINK -> "mailto:$text"
      else -> text
    },
  )
}

private fun PsiElement.inlineConceal(vararg conceals: TextRange, linkDestination: String? = null): MarkdownLivePreviewSpec.Conceal? {
  val ranges = conceals.filterNot { it.isEmpty }
  return if (ranges.isEmpty()) null else MarkdownLivePreviewSpec.Conceal(
    textRange.toMarkdownLivePreviewRange(),
    ranges.map { it.toMarkdownLivePreviewRange() },
    linkDestination,
  )
}

/** The comment spec of an HTML block or an inline HTML tag that is one closed HTML comment. */
private fun PsiElement.toHtmlCommentSpec(): MarkdownLivePreviewSpec.HtmlComment? {
  val text = node.chars.trimEnd()
  if (!text.startsWith("<!--") || !text.endsWith("-->") || text.indexOf("-->", 4) != text.length - 3) return null
  return MarkdownLivePreviewSpec.HtmlComment(TextRange.from(textRange.startOffset, text.length).toMarkdownLivePreviewRange())
}

private fun PsiElement.childList(): List<PsiElement> = node.getChildren(null).map { it.psi }

private fun String.markdownDestination(): String {
  return if (length >= 2 && first() == '<' && last() == '>') substring(1, length - 1) else this
}

private fun String.isLocalDestination(): Boolean {
  if (isBlank() || startsWith("//")) return false
  val colon = indexOf(':')
  if (colon <= 0) return true
  val hasScheme = take(colon).withIndex().all { [index, char] ->
    if (index == 0) char.isLetter() else char.isLetterOrDigit() || char == '+' || char == '.' || char == '-'
  }
  return !hasScheme || startsWith("file:", ignoreCase = true)
}

private fun String.isBlank(start: Int, end: Int): Boolean {
  for (offset in start until end) {
    if (!this[offset].isWhitespace()) return false
  }
  return true
}

private fun String.firstLineBreak(): Int {
  val lineFeed = indexOf('\n')
  val carriageReturn = indexOf('\r')
  return when {
    lineFeed < 0 -> carriageReturn
    carriageReturn < 0 -> lineFeed
    else -> minOf(lineFeed, carriageReturn)
  }
}

private fun Editor.isProjectTrusted(): Boolean {
  val project = this.project ?: return false
  return TrustedProjects.isProjectTrusted(project)
}
