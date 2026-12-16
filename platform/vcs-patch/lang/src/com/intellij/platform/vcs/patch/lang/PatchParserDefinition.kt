// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang

import com.intellij.extapi.psi.ASTWrapperPsiElement
import com.intellij.lang.ASTFactory
import com.intellij.lang.ASTNode
import com.intellij.lang.ParserDefinition
import com.intellij.lang.PsiParser
import com.intellij.lexer.Lexer
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.vcs.patch.lang.lexer.PatchLexer
import com.intellij.platform.vcs.patch.lang.parser.PatchParser
import com.intellij.platform.vcs.patch.lang.psi.PatchFile
import com.intellij.platform.vcs.patch.lang.psi.PatchFileSection
import com.intellij.platform.vcs.patch.lang.psi.PatchHunk
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine
import com.intellij.platform.vcs.patch.lang.psi.util.isDiffstatLine
import com.intellij.platform.vcs.patch.lang.reparse.isNearCountedHunk
import com.intellij.psi.FileViewProvider
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IFileElementType
import com.intellij.psi.tree.TokenSet

/**
 * Builds the tree of the [PatchLexer] tokens.
 * A [PatchTokenTypes.FILE_SECTION] wraps the lines of each file into a [PatchFileSection], by the rules of
 * [PatchFileSection].
 * A [PatchTokenTypes.HUNK] wraps the tokens of each hunk into a [PatchHunk], by the rules of [PatchHunk].
 * A [PatchTokenTypes.PATH_LINE] wraps each [PatchTokenTypes.COMMAND], [PatchTokenTypes.FILE_HEADER] and
 * [PatchTokenTypes.INDEX_LINE] token into a [PatchPathLine]. It also wraps each [PatchTokenTypes.TEXT] token of a
 * diffstat line, by [isDiffstatLine].
 */
internal class PatchParserDefinition : ParserDefinition {
  override fun createLexer(project: Project?): Lexer = PatchLexer()

  override fun createParser(project: Project?): PsiParser = PatchParser()

  override fun getFileNodeType(): IFileElementType = PatchTokenTypes.FILE

  override fun getCommentTokens(): TokenSet = TokenSet.EMPTY

  override fun getStringLiteralElements(): TokenSet = TokenSet.EMPTY

  override fun createElement(node: ASTNode): PsiElement = when (node.elementType) {
    PatchTokenTypes.PATH_LINE -> PatchPathLine(node)
    PatchTokenTypes.HUNK -> PatchHunk(node)
    PatchTokenTypes.FILE_SECTION -> PatchFileSection(node)
    else -> ASTWrapperPsiElement(node)
  }

  override fun createFile(viewProvider: FileViewProvider): PsiFile = PatchFile(viewProvider)

  /**
   * Accepts a new run of line breaks only. A space or a tab in a run of line breaks makes a line.
   * A run in a counted hunk or after it must reparse the hunk, because an empty line there takes a count.
   */
  override fun reparseSpace(originalSpaceNode: ASTNode, newWhiteSpaceSequence: CharSequence): ASTNode? {
    if (newWhiteSpaceSequence.isEmpty() || !newWhiteSpaceSequence.all(StringUtil::isLineBreak)) return null
    if (isNearCountedHunk(originalSpaceNode)) return null
    return ASTFactory.leaf(TokenType.WHITE_SPACE, newWhiteSpaceSequence.toString())
  }
}
