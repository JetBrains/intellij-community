// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.parser

import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.lexer.CONTEXT_HUNK_SEPARATOR
import com.intellij.platform.vcs.patch.lang.psi.PatchFileSection
import com.intellij.platform.vcs.patch.lang.psi.PatchHunk
import com.intellij.platform.vcs.patch.lang.psi.PatchHunkHeader
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine
import com.intellij.platform.vcs.patch.lang.psi.util.PatchHunkPaths
import com.intellij.platform.vcs.patch.lang.psi.util.isDiffstatLine
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.TokenSet
import org.jetbrains.annotations.ApiStatus

/**
 * The state of a [PatchStructureTracker] between two lines.
 * [paths] are the paths of the next hunk. [hunk] tells whether a hunk is open, and its format.
 * [inSection], [sectionHeader], [sectionFormat] and [sectionHasHunk] describe the open [PatchFileSection].
 * [inTrailingText] tells whether the lines since the last hunk of the open section are trailing text.
 * [pendingSection] tells whether the next section starts at the last `Index: ` line of the open section, see
 * [Step.opensPendingSection].
 */
@ApiStatus.Internal
data class PatchStructureState(
  internal val paths: PatchHunkPaths,
  val hunk: OpenHunk,
  internal val inSection: Boolean,
  internal val sectionHeader: SectionHeader,
  internal val sectionFormat: SectionFormat,
  internal val sectionHasHunk: Boolean,
  internal val inTrailingText: Boolean,
  internal val pendingSection: Boolean,
) {
  companion object {
    val INITIAL: PatchStructureState = PatchStructureState(PatchHunkPaths.NONE, OpenHunk.NONE, false, SectionHeader.NONE, SectionFormat.UNKNOWN, false, false, false)
  }
}

/**
 * The one definition of the structure of a patch above its [com.intellij.platform.vcs.patch.lang.lexer.PatchLexer] tokens.
 * [PatchParser] builds the PSI tree from its steps, and the structure walker of the editor highlighter builds its
 * segments from them. Thus the two cannot see different hunks, sections or hunk paths.
 *
 * Feed each token in text order to [step]. It returns the [Step] of the token.
 * A [TokenType.WHITE_SPACE] token changes nothing and gives no flag.
 *
 * The rules:
 * - A hunk token outside a hunk opens a [PatchHunk]. In a hunk, a [PatchTokenTypes.HUNK_HEADER] with one of the
 *   [HUNK_START_PREFIXES] opens a new one. Another token closes the open hunk.
 * - A hunk is unified, unless its header is the [CONTEXT_HUNK_SEPARATOR]. A hunk without a header is unified.
 * - Each [PatchTokenTypes.HUNK_HEADER] opens a hunk part: the run of hunk lines up to the next header.
 *   The range lines of a context hunk thus split it into its before part and its after part.
 * - [endsSection] and [opensSection] close and open a [PatchFileSection]. The [SectionHeader] and the [SectionFormat]
 *   of the section tell which lines end it.
 * - A [PatchTokenTypes.TEXT] line or an [PatchTokenTypes.INDEX_LINE] after a hunk of the open section opens a run of
 *   trailing text, see [Step.opensTrailingText]. The section stays open over the run, with its paths, as `PatchReader`
 *   skips these lines and keeps the file open. A hunk after the run thus gets the paths of the section. When the
 *   section closes after the run, the run is outside the section.
 * - An `Index: ` line after the header pair of a section without a hunk stays in the section, as `PatchReader` skips
 *   it. A hunk after the line thus gets the paths of the header pair.
 * - When an `Index: ` line stays in the open section, and only text lines follow it up to the close of the section,
 *   the next section starts at that `Index: ` line, see [Step.opensPendingSection]. Thus the `Index: ` line of each
 *   file of an IDEA patch starts the section of the file.
 * - A [PatchPathLine] is a command, a file header, an `Index: ` line or a diffstat line.
 * - The paths start empty at each open and each close of a section. Each path line changes them by
 *   [PatchHunkPaths.afterLine], and each hunk header by [PatchHunkPaths.afterHunkHeader].
 *   A path line after a hunk or after the header pair of the open section changes no path, because `PatchReader`
 *   skips the lines after the header pair up to the first hunk, and the lines between two hunks.
 */
@ApiStatus.Internal
class PatchStructureTracker(state: PatchStructureState = PatchStructureState.INITIAL) {
  var paths: PatchHunkPaths = state.paths
    private set

  /** The open hunk and its format. */
  var hunk: OpenHunk = state.hunk
    private set

  private var inSection = state.inSection
  private var sectionHeader = state.sectionHeader
  private var sectionFormat = state.sectionFormat
  private var sectionHasHunk = state.sectionHasHunk
  private var inTrailingText = state.inTrailingText

  /** True when the next section starts at an `Index: ` line of the open section, see [Step.opensPendingSection]. */
  internal var pendingSection: Boolean = state.pendingSection
    private set

  fun state(): PatchStructureState =
    PatchStructureState(paths, hunk, inSection, sectionHeader, sectionFormat, sectionHasHunk, inTrailingText, pendingSection)

  /** Returns true when the token of [type] opens a hunk without a header line. */
  fun opensHunkWithoutHeader(type: IElementType): Boolean =
    hunk == OpenHunk.NONE && type in HUNK_TOKENS && type != PatchTokenTypes.HUNK_HEADER

  /** Moves over the token of [type] from [start] to [end] of [text], and returns its [Step]. */
  fun step(type: IElementType, text: CharSequence, start: Int, end: Int): Step {
    if (type == TokenType.WHITE_SPACE) return Step.NONE
    if (type in HUNK_TOKENS) return hunkStep(type, text, start)
    var flags = 0
    if (hunk != OpenHunk.NONE) {
      flags = flags or Step.CLOSE_HUNK
      hunk = OpenHunk.NONE
    }
    if (inSection && !inTrailingText && opensTrailingText(type, sectionHasHunk)) {
      flags = flags or Step.OPEN_TRAILING_TEXT
      inTrailingText = true
    }
    var joinsSection = inSection
    if (inSection && endsSection(type, text, start, sectionHeader, sectionHasHunk, sectionFormat)) {
      joinsSection = false
      flags = flags or Step.CLOSE_SECTION
      if (pendingSection) flags = flags or Step.OPEN_PENDING_SECTION
      resetSection(open = pendingSection)
    }
    if (!inSection && opensSection(type, text, start)) {
      flags = flags or Step.OPEN_SECTION
      resetSection(open = true)
    }
    if (joinsSection && type == PatchTokenTypes.INDEX_LINE) {
      flags = flags or Step.START_PENDING_SECTION
      pendingSection = true
    }
    else if (type != PatchTokenTypes.TEXT) {
      pendingSection = false
    }
    if (type in PATH_LINE_TOKENS || type == PatchTokenTypes.TEXT && isDiffstatLine(text.subSequence(start, end))) {
      flags = flags or Step.PATH_LINE
      if (!(inSection && (sectionHasHunk || sectionHeader == SectionHeader.PAIR))) paths = paths.afterLine(text.subSequence(start, end))
    }
    sectionHeader = sectionHeader.afterLine(type)
    if (type == PatchTokenTypes.FILE_HEADER && sectionFormat == SectionFormat.UNKNOWN) {
      sectionFormat = if (text.startsWith("*** ", start)) SectionFormat.CONTEXT else SectionFormat.UNIFIED
    }
    return Step(flags)
  }

  private fun hunkStep(type: IElementType, text: CharSequence, start: Int): Step {
    var flags = 0
    val open = hunk != OpenHunk.NONE
    if (!open || opensNewHunk(type, text, start)) {
      if (open) flags = flags or Step.CLOSE_HUNK
      flags = flags or Step.OPEN_HUNK
      hunk = if (text.startsWith(CONTEXT_HUNK_SEPARATOR, start)) OpenHunk.CONTEXT else OpenHunk.UNIFIED
      if (sectionFormat == SectionFormat.UNKNOWN) {
        sectionFormat = if (hunk == OpenHunk.CONTEXT) SectionFormat.CONTEXT else SectionFormat.UNIFIED
      }
      sectionHasHunk = true
      inTrailingText = false
      pendingSection = false
    }
    if (type == PatchTokenTypes.HUNK_HEADER) {
      paths = paths.afterHunkHeader()
      return Step(flags or Step.OPEN_HUNK_PART)
    }
    return Step(flags or Step.HUNK_LINE)
  }

  private fun resetSection(open: Boolean) {
    inSection = open
    sectionHeader = SectionHeader.NONE
    sectionFormat = SectionFormat.UNKNOWN
    sectionHasHunk = false
    inTrailingText = false
    pendingSection = false
    paths = PatchHunkPaths.NONE
  }
}

/** Whether a hunk is open at a point of a patch, and its format. */
@ApiStatus.Internal
enum class OpenHunk {
  /** No hunk is open. */
  NONE,
  UNIFIED,
  CONTEXT,
}

/** The header lines of a [PatchFileSection] so far. It tells which lines end the section, see [endsSection]. */
@ApiStatus.Internal
enum class SectionHeader {
  /** No command and no file header. */
  NONE,

  /** A command, as a `diff` line, and no file header. */
  COMMAND,

  /** One file header. */
  FILE_HEADER,

  /** The header pair of a file: two file headers, as `--- ` and `+++ `, or `*** ` and `--- `. */
  PAIR;

  /** Returns the header after a line of [type]. */
  internal fun afterLine(type: IElementType): SectionHeader = when (type) {
    PatchTokenTypes.FILE_HEADER -> if (this == NONE || this == COMMAND) FILE_HEADER else PAIR
    PatchTokenTypes.COMMAND -> if (this == NONE) COMMAND else this
    else -> this
  }
}

/**
 * The diff format of a [PatchFileSection]: the format of its first file header, or else of its first hunk.
 * A `*** ` header or a context hunk gives [CONTEXT]. Another file header or hunk gives [UNIFIED].
 * The format tells which file header ends the section, see [startsFile].
 */
@ApiStatus.Internal
enum class SectionFormat {
  /** The section has no file header and no hunk yet. */
  UNKNOWN,
  UNIFIED,
  CONTEXT,
}

/** What one token does to the structure, by [PatchStructureTracker.step]. */
@JvmInline
@ApiStatus.Internal
value class Step internal constructor(private val flags: Int) {
  internal val closesHunk: Boolean get() = has(CLOSE_HUNK)
  internal val closesSection: Boolean get() = has(CLOSE_SECTION)
  internal val opensSection: Boolean get() = has(OPEN_SECTION)
  internal val opensHunk: Boolean get() = has(OPEN_HUNK)

  /**
   * The token is the first line of trailing text after a hunk of the open section. The section closes before this line
   * when a close of the section ends the run of trailing text, and it stays open when a hunk follows the run.
   */
  internal val opensTrailingText: Boolean get() = has(OPEN_TRAILING_TEXT)

  /**
   * The token is an `Index: ` line that stays in the open section: after a hunk, or after the header pair of a section
   * without a hunk. The next section starts at the last such line when only text lines follow it up to the close of
   * the section, see [opensPendingSection].
   */
  internal val startsPendingSection: Boolean get() = has(START_PENDING_SECTION)

  /**
   * The token closes the open section, and the next section starts at the last `Index: ` line of
   * [startsPendingSection] instead of at the token. The token is then a later line of the next section.
   * The step gives [closesSection] and not [opensSection].
   */
  internal val opensPendingSection: Boolean get() = has(OPEN_PENDING_SECTION)

  /** The token is a hunk header. It opens a hunk part. */
  val opensHunkPart: Boolean get() = has(OPEN_HUNK_PART)

  /** The token is a line of a hunk body. */
  val isHunkLine: Boolean get() = has(HUNK_LINE)
  internal val isPathLine: Boolean get() = has(PATH_LINE)

  private fun has(flag: Int): Boolean = flags and flag != 0

  companion object {
    internal val NONE: Step = Step(0)

    internal const val CLOSE_HUNK: Int = 1
    internal const val CLOSE_SECTION: Int = 2
    internal const val OPEN_SECTION: Int = 4
    internal const val OPEN_HUNK: Int = 8
    internal const val OPEN_HUNK_PART: Int = 16
    internal const val HUNK_LINE: Int = 32
    internal const val PATH_LINE: Int = 64
    internal const val OPEN_TRAILING_TEXT: Int = 128
    internal const val START_PENDING_SECTION: Int = 256
    internal const val OPEN_PENDING_SECTION: Int = 512
  }
}

/** Returns true when the line of [type] at [offset] of [text] opens a new [PatchHunk] after a hunk line. */
internal fun opensNewHunk(type: IElementType, text: CharSequence, offset: Int): Boolean =
  type == PatchTokenTypes.HUNK_HEADER && HUNK_START_PREFIXES.any { text.startsWith(it, offset) }

/**
 * Returns true when the line of [type] at [offset] of [text] ends the open [PatchFileSection].
 * [header], [hasHunk] and [format] tell the [SectionHeader] of the section, whether it has a [PatchHunk], and its
 * [SectionFormat].
 * A hunk line never comes here: it joins the open section. A text line never ends a section.
 * The file header that [startsFile] in [format] ends a section with a hunk or a header pair, as `PatchReader` starts
 * a file there. Another file header stays in the section, as `PatchReader` skips it.
 * An `Index: ` line stays in such a section too, see [opensTrailingText] and [Step.startsPendingSection].
 */
internal fun endsSection(type: IElementType, text: CharSequence, offset: Int, header: SectionHeader, hasHunk: Boolean, format: SectionFormat): Boolean = when (type) {
  PatchTokenTypes.INDEX_LINE -> !hasHunk && header != SectionHeader.PAIR
  PatchTokenTypes.COMMAND -> header != SectionHeader.NONE || hasHunk
  PatchTokenTypes.FILE_HEADER -> (hasHunk || header == SectionHeader.PAIR) && startsFile(text, offset, format)
  else -> false
}

/**
 * Returns true when the file header line at [offset] of [text] starts a file in [format]: a `--- ` line in a unified
 * diff, a `*** ` line in a context diff. A section with a hunk or a header pair has a format, so [SectionFormat.UNKNOWN]
 * gives false.
 */
internal fun startsFile(text: CharSequence, offset: Int, format: SectionFormat): Boolean = when (format) {
  SectionFormat.UNIFIED -> text.startsWith("--- ", offset)
  SectionFormat.CONTEXT -> text.startsWith("*** ", offset)
  SectionFormat.UNKNOWN -> false
}

/**
 * Returns true when the line of [type] opens a run of trailing text in a section, and [hasHunk] tells whether the
 * section has a [PatchHunk]. The section can close before such a line, see [Step.opensTrailingText].
 */
internal fun opensTrailingText(type: IElementType, hasHunk: Boolean): Boolean =
  hasHunk && (type == PatchTokenTypes.TEXT || type == PatchTokenTypes.INDEX_LINE)

/** Returns true when the line of [type] at [offset] of [text] opens a [PatchFileSection] when no section is open. */
internal fun opensSection(type: IElementType, text: CharSequence, offset: Int): Boolean = when (type) {
  PatchTokenTypes.INDEX_LINE, PatchTokenTypes.COMMAND -> true
  PatchTokenTypes.FILE_HEADER -> !text.startsWith("+++ ", offset)
  else -> false
}

/** A new [PatchHunk] opens only at a [PatchTokenTypes.HUNK_HEADER] with one of these starts. */
internal val HUNK_START_PREFIXES: Array<String> = arrayOf("@@", CONTEXT_HUNK_SEPARATOR)

private val PATH_LINE_TOKENS = TokenSet.create(PatchTokenTypes.COMMAND, PatchTokenTypes.FILE_HEADER, PatchTokenTypes.INDEX_LINE)

/** The tokens of a [PatchHunk]. */
@ApiStatus.Internal
val HUNK_TOKENS: TokenSet = TokenSet.orSet(PatchHunkHeader.HUNK_LINES, TokenSet.create(PatchTokenTypes.HUNK_HEADER, PatchTokenTypes.CHANGED_LINE))
