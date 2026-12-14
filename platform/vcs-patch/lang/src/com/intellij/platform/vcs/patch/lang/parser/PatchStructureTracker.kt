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
 * [inSection], [sectionHasHeader] and [sectionHasHunk] describe the open [PatchFileSection].
 */
@ApiStatus.Internal
data class PatchStructureState(
  internal val paths: PatchHunkPaths,
  val hunk: OpenHunk,
  internal val inSection: Boolean,
  internal val sectionHasHeader: Boolean,
  internal val sectionHasHunk: Boolean,
) {
  companion object {
    val INITIAL: PatchStructureState = PatchStructureState(PatchHunkPaths.NONE, OpenHunk.NONE, false, false, false)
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
 * - [endsSection] and [opensSection] close and open a [PatchFileSection].
 * - A [PatchPathLine] is a command, a file header, an `Index: ` line or a diffstat line.
 * - The paths start empty at each open and each close of a section. Each path line changes them by
 *   [PatchHunkPaths.afterLine], and each hunk header by [PatchHunkPaths.afterHunkHeader].
 */
@ApiStatus.Internal
class PatchStructureTracker(state: PatchStructureState = PatchStructureState.INITIAL) {
  var paths: PatchHunkPaths = state.paths
    private set

  /** The open hunk and its format. */
  var hunk: OpenHunk = state.hunk
    private set

  private var inSection = state.inSection
  private var sectionHasHeader = state.sectionHasHeader
  private var sectionHasHunk = state.sectionHasHunk

  fun state(): PatchStructureState = PatchStructureState(paths, hunk, inSection, sectionHasHeader, sectionHasHunk)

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
    if (inSection && endsSection(type, text, start, sectionHasHeader, sectionHasHunk)) {
      flags = flags or Step.CLOSE_SECTION
      resetSection(open = false)
    }
    if (!inSection && opensSection(type, text, start)) {
      flags = flags or Step.OPEN_SECTION
      resetSection(open = true)
    }
    if (isSectionHeader(type)) sectionHasHeader = true
    if (type in PATH_LINE_TOKENS || type == PatchTokenTypes.TEXT && isDiffstatLine(text.subSequence(start, end))) {
      flags = flags or Step.PATH_LINE
      paths = paths.afterLine(text.subSequence(start, end))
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
      sectionHasHunk = true
    }
    if (type == PatchTokenTypes.HUNK_HEADER) {
      paths = paths.afterHunkHeader()
      return Step(flags or Step.OPEN_HUNK_PART)
    }
    return Step(flags or Step.HUNK_LINE)
  }

  private fun resetSection(open: Boolean) {
    inSection = open
    sectionHasHeader = false
    sectionHasHunk = false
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

/** What one token does to the structure, by [PatchStructureTracker.step]. */
@JvmInline
@ApiStatus.Internal
value class Step internal constructor(private val flags: Int) {
  internal val closesHunk: Boolean get() = has(CLOSE_HUNK)
  internal val closesSection: Boolean get() = has(CLOSE_SECTION)
  internal val opensSection: Boolean get() = has(OPEN_SECTION)
  internal val opensHunk: Boolean get() = has(OPEN_HUNK)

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
  }
}

/** Returns true when the line of [type] at [offset] of [text] opens a new [PatchHunk] after a hunk line. */
internal fun opensNewHunk(type: IElementType, text: CharSequence, offset: Int): Boolean =
  type == PatchTokenTypes.HUNK_HEADER && HUNK_START_PREFIXES.any { text.startsWith(it, offset) }

/**
 * Returns true when the line of [type] at [offset] of [text] ends the open [PatchFileSection].
 * [hasHeader] and [hasHunk] tell whether the section has a [isSectionHeader] line and a [PatchHunk].
 * A hunk line never comes here: it joins the open section.
 */
internal fun endsSection(type: IElementType, text: CharSequence, offset: Int, hasHeader: Boolean, hasHunk: Boolean): Boolean = when (type) {
  PatchTokenTypes.INDEX_LINE -> true
  PatchTokenTypes.COMMAND -> hasHeader || hasHunk
  PatchTokenTypes.FILE_HEADER -> hasHunk && !text.startsWith("+++ ", offset)
  PatchTokenTypes.TEXT -> hasHunk
  else -> false
}

/** Returns true when the line of [type] at [offset] of [text] opens a [PatchFileSection] when no section is open. */
internal fun opensSection(type: IElementType, text: CharSequence, offset: Int): Boolean = when (type) {
  PatchTokenTypes.INDEX_LINE, PatchTokenTypes.COMMAND -> true
  PatchTokenTypes.FILE_HEADER -> !text.startsWith("+++ ", offset)
  else -> false
}

/** Returns true for a line of [type] that gives a [PatchFileSection] its header, see [endsSection]. */
internal fun isSectionHeader(type: IElementType): Boolean = type == PatchTokenTypes.COMMAND || type == PatchTokenTypes.FILE_HEADER

/** A new [PatchHunk] opens only at a [PatchTokenTypes.HUNK_HEADER] with one of these starts. */
internal val HUNK_START_PREFIXES: Array<String> = arrayOf("@@", CONTEXT_HUNK_SEPARATOR)

private val PATH_LINE_TOKENS = TokenSet.create(PatchTokenTypes.COMMAND, PatchTokenTypes.FILE_HEADER, PatchTokenTypes.INDEX_LINE)

/** The tokens of a [PatchHunk]. */
@ApiStatus.Internal
val HUNK_TOKENS: TokenSet = TokenSet.orSet(PatchHunkHeader.HUNK_LINES, TokenSet.create(PatchTokenTypes.HUNK_HEADER, PatchTokenTypes.CHANGED_LINE))
