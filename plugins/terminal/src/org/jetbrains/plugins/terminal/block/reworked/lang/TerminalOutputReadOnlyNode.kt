// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.terminal.block.reworked.lang

import com.intellij.lang.ASTNode
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.psi.PsiElement
import com.intellij.psi.tree.IElementType
import com.intellij.util.IncorrectOperationException
import org.jetbrains.annotations.ApiStatus

/**
 * The common part of [TerminalOutputPsiFile] and [TerminalOutputElement].
 * Each one is a PSI element and its own AST node at the same time.
 * Only the terminal output model changes the content, so every PSI and AST modification throws [IncorrectOperationException].
 */
@ApiStatus.Internal
sealed class TerminalOutputReadOnlyNode : UserDataHolderBase(), PsiElement, ASTNode {
  abstract override fun clone(): TerminalOutputReadOnlyNode

  abstract override fun getStartOffsetInParent(): Int

  override fun add(element: PsiElement): PsiElement {
    throw IncorrectOperationException()
  }

  override fun addBefore(element: PsiElement, anchor: PsiElement?): PsiElement {
    throw IncorrectOperationException()
  }

  override fun addAfter(element: PsiElement, anchor: PsiElement?): PsiElement {
    throw IncorrectOperationException()
  }

  @Deprecated("Deprecated in PsiElement interface")
  override fun checkAdd(element: PsiElement) {
    throw IncorrectOperationException()
  }

  override fun addRange(first: PsiElement?, last: PsiElement?): PsiElement {
    throw IncorrectOperationException()
  }

  override fun addRangeBefore(first: PsiElement, last: PsiElement, anchor: PsiElement?): PsiElement {
    throw IncorrectOperationException()
  }

  override fun addRangeAfter(first: PsiElement?, last: PsiElement?, anchor: PsiElement?): PsiElement {
    throw IncorrectOperationException()
  }

  override fun delete() {
    throw IncorrectOperationException()
  }

  @Deprecated("Deprecated in PsiElement interface")
  override fun checkDelete() {
    throw IncorrectOperationException()
  }

  override fun deleteChildRange(first: PsiElement?, last: PsiElement?) {
    throw IncorrectOperationException()
  }

  override fun replace(newElement: PsiElement): PsiElement {
    throw IncorrectOperationException()
  }

  //--------------------------------- ASTNode implementation ---------------------------------

  override fun getTreeNext(): ASTNode? {
    return null
  }

  override fun getTreePrev(): ASTNode? {
    return null
  }

  override fun addChild(child: ASTNode) {
    throw IncorrectOperationException()
  }

  override fun addChild(child: ASTNode, anchorBefore: ASTNode?) {
    throw IncorrectOperationException()
  }

  override fun addLeaf(leafType: IElementType, leafText: CharSequence, anchorBefore: ASTNode?) {
    throw IncorrectOperationException()
  }

  override fun removeChild(child: ASTNode) {
    throw IncorrectOperationException()
  }

  override fun removeRange(firstNodeToRemove: ASTNode, firstNodeToKeep: ASTNode?) {
    throw IncorrectOperationException()
  }

  override fun replaceChild(oldChild: ASTNode, newChild: ASTNode) {
    throw IncorrectOperationException()
  }

  override fun replaceAllChildrenToChildrenOf(anotherParent: ASTNode) {
    throw IncorrectOperationException()
  }

  override fun addChildren(firstChild: ASTNode, firstChildToNotAdd: ASTNode?, anchorBefore: ASTNode?) {
    throw IncorrectOperationException()
  }

  override fun getPsi(): PsiElement {
    return this
  }

  override fun <T : PsiElement?> getPsi(clazz: Class<T?>): T? {
    if (!clazz.isInstance(this)) {
      Logger.getInstance(javaClass).error("Unexpected PSI class. Expected: $clazz got: $this")
    }
    @Suppress("UNCHECKED_CAST")
    return this as T?
  }
}
