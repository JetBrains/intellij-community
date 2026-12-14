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
 */
private class PatchTreeParser(private val builder: PsiBuilder) {
  private val tracker = PatchStructureTracker()
  private var section: PsiBuilder.Marker? = null
  private var hunk: PsiBuilder.Marker? = null

  fun parse() {
    while (!builder.eof()) {
      val start = builder.currentOffset
      val step = tracker.step(builder.tokenType!!, builder.originalText, start, builder.rawTokenTypeStart(1))
      if (step.closesHunk) closeHunk()
      if (step.closesSection) closeSection()
      if (step.opensSection) section = builder.mark()
      if (step.opensHunk) hunk = builder.mark()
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
    closeSection()
  }

  private fun closeSection() {
    section?.done(PatchTokenTypes.FILE_SECTION)
    section = null
  }

  /** Collapses the open hunk into an unparsed [PatchTokenTypes.HUNK] node. */
  private fun closeHunk() {
    hunk?.collapse(PatchTokenTypes.HUNK)
    hunk = null
  }
}
