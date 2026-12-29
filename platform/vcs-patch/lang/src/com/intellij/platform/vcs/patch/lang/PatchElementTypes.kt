// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang

import com.intellij.lang.ASTNode
import com.intellij.lang.Language
import com.intellij.lang.PsiBuilderFactory
import com.intellij.openapi.project.Project
import com.intellij.platform.vcs.patch.lang.lexer.PatchLexer
import com.intellij.platform.vcs.patch.lang.reparse.isReparseablePatchBlock
import com.intellij.platform.vcs.patch.lang.reparse.isValidPatchBlock
import com.intellij.platform.vcs.patch.lang.reparse.parsePatchBlocks
import com.intellij.platform.vcs.patch.lang.reparse.reparseLine
import com.intellij.platform.vcs.patch.lang.psi.PatchFileSection
import com.intellij.platform.vcs.patch.lang.psi.PatchHunk
import com.intellij.platform.vcs.patch.lang.psi.PatchHunkLineElement
import com.intellij.platform.vcs.patch.lang.psi.PatchTextLine
import com.intellij.psi.PsiElement
import com.intellij.psi.impl.source.tree.LazyParseableElement
import com.intellij.psi.tree.ICustomParsingType
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.ILeafElementType
import com.intellij.psi.tree.IReparseableElementType
import com.intellij.psi.tree.IReparseableElementTypeBase
import com.intellij.psi.tree.IReparseableLeafElementType
import com.intellij.util.CharTable

/** A line token. An edit inside one line replaces only its leaf, by the rules of [reparseLine]. */
internal open class PatchTokenType(debugName: String) : IElementType(debugName, PatchLanguage), IReparseableLeafElementType<ASTNode> {
  override fun reparseLeaf(leaf: ASTNode, newText: CharSequence): ASTNode? = reparseLine(leaf, newText)
}

/** The [PatchTokenTypes.TEXT] token. Its leaf is a [PatchTextLine]. */
internal class PatchTextTokenType : PatchTokenType("TEXT"), ILeafElementType {
  override fun createLeafNode(leafText: CharSequence): ASTNode = PatchTextLine(this, leafText)
}

/** A hunk line token. Its leaf is a [PatchHunkLineElement]. */
internal class PatchHunkLineTokenType(debugName: String) : PatchTokenType(debugName), ILeafElementType {
  override fun createLeafNode(leafText: CharSequence): ASTNode = PatchHunkLineElement(this, leafText)
}

/**
 * The type of a [PatchHunk]. The parser collapses the tokens of each hunk into an unparsed node of this type.
 * The first access to a child of the node lexes the hunk text again and makes a leaf for each token.
 *
 * Thus a reparse of the whole file compares each hunk of the old tree with the new hunk by the text only, and the
 * diff of the trees does not visit the lines of a hunk with the same text.
 *
 * The lexer of a hunk starts in the initial state of [PatchLexer]. The first line of a hunk gives the same token in
 * this state as in the file: a hunk header gives the same token in each state, and a hunk without a header starts only
 * in the initial state. The header of a counted hunk gives the same counts in each state. The state after each line
 * depends only on the lines of the hunk before it, so the other lines also keep their tokens.
 * An edit inside the hunk reparses only the hunk, by the rules of [isReparseablePatchBlock].
 */
internal class PatchHunkType : IReparseableElementType("HUNK", PatchLanguage) {
  override fun isReparseable(currentNode: ASTNode, newText: CharSequence, fileLanguage: Language, project: Project): Boolean =
    isReparseablePatchBlock(currentNode, newText)

  override fun createNode(text: CharSequence?): ASTNode = LazyParseableElement(this, text)

  override fun doParseContents(chameleon: ASTNode, psi: PsiElement): ASTNode? {
    val builder = PsiBuilderFactory.getInstance().createBuilder(psi.project, chameleon, PatchLexer(), PatchLanguage, chameleon.chars)
    val root = builder.mark()
    while (!builder.eof()) builder.advanceLexer()
    root.done(this)
    return builder.treeBuilt.firstChildNode
  }
}

/**
 * The type of a [PatchFileSection]. An edit inside the section reparses only the section, by the rules of
 * [isReparseablePatchBlock].
 *
 * The parser makes a plain composite of this type, not a lazy one, because a section holds few lines and the
 * [PatchHunk] nodes. [ICustomParsingType] lets `BlockSupportImpl` reparse a plain composite.
 */
internal class PatchBlockType(debugName: String) : IElementType(debugName, PatchLanguage), IReparseableElementTypeBase, ICustomParsingType {
  override fun isReparseable(currentNode: ASTNode, newText: CharSequence, fileLanguage: Language, project: Project): Boolean =
    isReparseablePatchBlock(currentNode, newText)

  override fun parse(text: CharSequence, table: CharTable): ASTNode = parsePatchBlocks(text)

  override fun isValidReparse(oldNode: ASTNode, newNode: ASTNode): Boolean = isValidPatchBlock(oldNode, newNode)

  override fun parseContents(chameleon: ASTNode): ASTNode =
    throw UnsupportedOperationException("The parser makes no lazy $this node")
}
