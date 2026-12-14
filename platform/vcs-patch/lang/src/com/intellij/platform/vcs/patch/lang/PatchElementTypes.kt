// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang

import com.intellij.lang.ASTNode
import com.intellij.lang.PsiBuilderFactory
import com.intellij.platform.vcs.patch.lang.lexer.PatchLexer
import com.intellij.platform.vcs.patch.lang.psi.PatchHunk
import com.intellij.platform.vcs.patch.lang.psi.PatchTextLine
import com.intellij.psi.PsiElement
import com.intellij.psi.impl.source.tree.LazyParseableElement
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.ILazyParseableElementType
import com.intellij.psi.tree.ILeafElementType

/** A line token. */
internal open class PatchTokenType(debugName: String) : IElementType(debugName, PatchLanguage)

/** The [PatchTokenTypes.TEXT] token. Its leaf is a [PatchTextLine]. */
internal class PatchTextTokenType : PatchTokenType("TEXT"), ILeafElementType {
  override fun createLeafNode(leafText: CharSequence): ASTNode = PatchTextLine(this, leafText)
}

/**
 * The type of a [PatchHunk]. The parser collapses the tokens of each hunk into an unparsed node of this type.
 * The first access to a child of the node lexes the hunk text again and makes a leaf for each token.
 *
 * The lexer of a hunk starts in the initial state of [PatchLexer]. The first line of a hunk gives the same token in
 * this state as in the file: a hunk header gives the same token in each state, and a hunk without a header starts only
 * in the initial state. The state does not change between the lines of a hunk, so the other lines also keep their
 * tokens.
 */
internal class PatchHunkType : ILazyParseableElementType("HUNK", PatchLanguage) {
  override fun createNode(text: CharSequence?): ASTNode = LazyParseableElement(this, text)

  override fun doParseContents(chameleon: ASTNode, psi: PsiElement): ASTNode? {
    val builder = PsiBuilderFactory.getInstance().createBuilder(psi.project, chameleon, PatchLexer(), PatchLanguage, chameleon.chars)
    val root = builder.mark()
    while (!builder.eof()) builder.advanceLexer()
    root.done(this)
    return builder.treeBuilt.firstChildNode
  }
}
