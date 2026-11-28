// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.psi

import com.intellij.lang.ASTFactory
import com.intellij.lang.ASTNode
import com.intellij.psi.JavaTokenType
import com.intellij.psi.impl.source.tree.CompositeElement
import com.intellij.psi.impl.source.tree.JavaElementType
import com.intellij.psi.impl.source.tree.LazyParseableElement
import com.intellij.psi.impl.source.tree.TreeUtil
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/** The leaf walks of [TreeUtil] with `expandChameleons = false` take an unparsed lazy node as a leaf and do not parse it. */
@TestApplication
class TreeUtilChameleonTest {
  @Test
  fun testFindLastLeafDoesNotParseANestedCodeBlock() {
    val (method, block) = methodWithUnparsedBody()
    assertSame(block, TreeUtil.findLastLeaf(method, false), "the walk must take the unparsed code block as the leaf")
    assertFalse(block.isParsed, "the walk must not parse the code block")
  }

  @Test
  fun testPrevLeafDoesNotParseACodeBlockBefore() {
    val (method, block) = methodWithUnparsedBody()
    val parent = ASTFactory.composite(JavaElementType.CLASS)
    val semicolon = ASTFactory.leaf(JavaTokenType.SEMICOLON, ";")
    parent.rawAddChildren(method as CompositeElement)
    parent.rawAddChildren(semicolon)
    assertSame(block, TreeUtil.prevLeaf(semicolon, false), "the walk must take the unparsed code block as the leaf")
    assertFalse(block.isParsed, "the walk must not parse the code block")
  }

  /** Returns a method node `m { int a = 1; }` whose code block is unparsed, and this code block. */
  private fun methodWithUnparsedBody(): Pair<ASTNode, LazyParseableElement> {
    val method = ASTFactory.composite(JavaElementType.METHOD)
    method.rawAddChildren(ASTFactory.leaf(JavaTokenType.IDENTIFIER, "m"))
    val block = ASTFactory.lazy(JavaElementType.CODE_BLOCK, "{ int a = 1; }")
    method.rawAddChildren(block)
    assertFalse(block.isParsed, "the code block must start unparsed")
    return method to block
  }
}
