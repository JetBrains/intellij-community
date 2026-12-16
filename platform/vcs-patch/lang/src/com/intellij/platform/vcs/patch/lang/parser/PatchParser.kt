// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.parser

import com.intellij.lang.ASTNode
import com.intellij.lang.LightPsiParser
import com.intellij.lang.PsiBuilder
import com.intellij.lang.PsiParser
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.psi.PatchFileSection
import com.intellij.platform.vcs.patch.lang.psi.PatchHunk
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine
import com.intellij.psi.tree.IElementType

/** Parses a patch by the rules of [com.intellij.platform.vcs.patch.lang.PatchParserDefinition]. A light tree builder can use it too. */
internal class PatchParser : PsiParser, LightPsiParser {
  override fun parse(root: IElementType, builder: PsiBuilder): ASTNode {
    parseLight(root, builder)
    return builder.treeBuilt
  }

  override fun parseLight(root: IElementType, builder: PsiBuilder) {
    val marker = builder.mark()
    PatchTreeParser(builder).parse()
    marker.done(root)
  }
}

/**
 * Wraps the tokens of [builder] into the [PatchFileSection], [PatchHunk] and [PatchPathLine] composites.
 * The [PatchStructureTracker] decides each open and each close.
 * A run of trailing text stays in its section only when a hunk follows it, see [Step.opensTrailingText].
 * When the section closes, the next section can start at an `Index: ` line of the section, see
 * [Step.opensPendingSection].
 */
private class PatchTreeParser(private val builder: PsiBuilder) {
  private val tracker = PatchStructureTracker()
  private var section: PsiBuilder.Marker? = null
  private var hunk: PsiBuilder.Marker? = null

  /** The start of the run of trailing text in the open section. */
  private var trailingText: PsiBuilder.Marker? = null

  /** The `Index: ` line of the open section where the next section starts, see [Step.startsPendingSection]. */
  private var pendingSection: PsiBuilder.Marker? = null

  fun parse() {
    while (!builder.eof()) {
      val start = builder.currentOffset
      val step = tracker.step(builder.tokenType!!, builder.originalText, start, builder.rawTokenTypeStart(1))
      if (step.closesHunk) closeHunk()
      if (step.closesSection) closeSection(step.opensPendingSection)
      if (step.opensSection) section = builder.mark()
      if (step.opensHunk) {
        dropTrailingText()
        hunk = builder.mark()
      }
      if (step.opensTrailingText) trailingText = builder.mark()
      if (step.startsPendingSection) {
        pendingSection?.drop()
        pendingSection = builder.mark()
      }
      else if (!tracker.pendingSection) {
        pendingSection?.drop()
        pendingSection = null
      }
      if (step.isPathLine) {
        val pathLine = builder.mark()
        builder.advanceLexer()
        pathLine.done(PatchTokenTypes.PATH_LINE)
      }
      else {
        builder.advanceLexer()
      }
    }
    closeHunk()
    closeSection(openPending = pendingSection != null)
    section?.done(PatchTokenTypes.FILE_SECTION)
  }

  /**
   * Closes the open section. A run of trailing text stays outside it.
   * With [openPending], the next section opens at the `Index: ` line of [pendingSection]. Without a run of trailing
   * text, the section then ends before that line.
   */
  private fun closeSection(openPending: Boolean) {
    val end = trailingText ?: pendingSection.takeIf { openPending }
    if (end != null) {
      section?.doneBefore(PatchTokenTypes.FILE_SECTION, end)
    }
    else {
      section?.done(PatchTokenTypes.FILE_SECTION)
    }
    section = if (openPending) pendingSection else null
    if (!openPending) pendingSection?.drop()
    pendingSection = null
    trailingText?.drop()
    trailingText = null
  }

  private fun dropTrailingText() {
    trailingText?.drop()
    trailingText = null
    pendingSection?.drop()
    pendingSection = null
  }

  /** Collapses the open hunk into an unparsed [PatchTokenTypes.HUNK] node. */
  private fun closeHunk() {
    hunk?.collapse(PatchTokenTypes.HUNK)
    hunk = null
  }
}
