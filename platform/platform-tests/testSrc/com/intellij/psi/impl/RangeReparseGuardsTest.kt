// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl

import com.intellij.diagnostic.PluginException
import com.intellij.lang.ASTNode
import com.intellij.lang.FileASTNode
import com.intellij.lang.Language
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.UnknownFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.source.DummyHolder
import com.intellij.psi.impl.source.DummyHolderFactory
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.psi.impl.source.tree.CompositePsiElement
import com.intellij.psi.impl.source.tree.LeafPsiElement
import com.intellij.psi.impl.source.tree.PsiWhiteSpaceImpl
import com.intellij.psi.impl.source.tree.TreeElement
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.IReparseableChildrenElementType
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.runInEdtAndWait
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The guards of the platform around a range reparse of [IReparseableChildrenElementType].
 * A failure of the type costs the range reparse only. The safe points of a type are checked against its parser.
 * A sample of the range reparses is replayed from the texts of the file on a background thread.
 * The first two cases use a type on a tree of plain tokens, so they need no language. The replay uses a Java file.
 */
@TestApplication
class RangeReparseGuardsTest {
  private val project: Project get() = projectFixture.get()

  @Test
  fun testFailureOfTheTypeIsLoggedForThePluginAndTheRangeReparseIsSkipped() = runInEdtAndWait {
    val failure = IllegalStateException("broken isSafePoint")
    val type = FakeContainerType(isSafePoint = { throw failure }, declares = { true })
    val (holder, container) = tree(type, "a b c }")
    var result: NodeReparse.Replaced? = null
    val logged = LoggedErrorProcessor.executeAndReturnLoggedError {
      result = BlockSupportImpl.reparseIncrementally(holder, holder.treeElement, TextRange(2, 3), "a x c }")
    }
    assertNull(result, "the range reparse and the node reparse of the container")
    assertInstanceOf(PluginException::class.java, logged)
    assertEquals(failure, logged.cause)
    assertTrue(logged.message!!.contains(container.elementType.toString()), logged.message)
  }

  @Test
  fun testSafePointsThatTheParserDeclaresPassTheCheck() = runInEdtAndWait {
    val type = FakeContainerType(isSafePoint = { true }, declares = { true })
    val (_, container) = tree(type, "a b c }")
    assertNull(RangeReparseVerifier.checkSafePoints(container))
  }

  @Test
  fun testSafePointWithoutADeclarationOfTheParserFailsTheCheck() = runInEdtAndWait {
    // The parser declares no safe point at `c`, but the type says yes for it.
    val type = FakeContainerType(isSafePoint = { true }, declares = { it != "c" })
    val (_, container) = tree(type, "a b c }")
    val problem = RangeReparseVerifier.checkSafePoints(container)!!
    assertTrue(problem.contains("declares no safe point"), problem)
    assertTrue(problem.contains("at 4"), problem)
  }

  @Test
  fun testRangeParseThatDiffersFromTheFullParseFailsTheCheck() = runInEdtAndWait {
    val type = FakeContainerType(isSafePoint = { true }, declares = { true }, tokenTypeOf = { if (it == "b") OTHER_TOKEN else TOKEN })
    val (_, container) = tree(type, "a b c }")
    val problem = RangeReparseVerifier.checkSafePoints(container)!!
    assertTrue(problem.contains("differs from the full parse"), problem)
  }

  /** A dummy holder with one node of [type] whose children are the space-separated tokens of [text] and the spaces. */
  private fun tree(type: FakeContainerType, text: String): Pair<DummyHolder, ASTNode> {
    val holder = DummyHolderFactory.createHolder(PsiManager.getInstance(project), null)
    val container = FakeContainer(type)
    for (child in leaves(text) { TOKEN }) {
      container.rawAddChildren(child)
    }
    holder.treeElement.rawAddChildren(container)
    return holder to container
  }

  private class FakeContainer(type: IElementType) : CompositePsiElement(type)

  /**
   * A container type for a text of space-separated tokens. [isSafePoint] answers for the text of an old child.
   * The parse of a range declares a safe point at each token whose text passes [declares], and at the end of the text.
   * [tokenTypeOf] gives the type of a token in a range parse; the full tree always uses [TOKEN].
   */
  private class FakeContainerType(
    val isSafePoint: (String) -> Boolean,
    val declares: (String) -> Boolean,
    val tokenTypeOf: (String) -> IElementType = { TOKEN },
  ) : IElementType("FAKE_CONTAINER", Language.ANY), IReparseableChildrenElementType {
    override fun isSafePoint(container: ASTNode, child: ASTNode): Boolean = isSafePoint(child.text)

    override fun reparseChildren(
      container: ASTNode,
      first: ASTNode,
      newText: CharSequence,
      reparse: IReparseableChildrenElementType.ChildrenReparse,
    ): ASTNode? {
      val stop = reparse as ChildrenReparseStop
      val fragment = FakeContainer(this)
      var offset = 0
      for (child in leaves(newText.toString(), tokenTypeOf)) {
        val text = child.text
        if (text.isNotBlank() && declares(text) && stop.isStopAt(offset)) {
          return fragment
        }
        fragment.rawAddChildren(child)
        offset += text.length
      }
      return if (stop.isStopAt(offset)) fragment else null
    }
  }

  companion object {
    private val projectFixture = projectFixture()
    private val TOKEN = IElementType("FAKE_TOKEN", Language.ANY)
    private val OTHER_TOKEN = IElementType("OTHER_FAKE_TOKEN", Language.ANY)

    /** The leaves of [text]: a token leaf for each run of non-space chars, and a whitespace leaf for each space. */
    private fun leaves(text: String, tokenTypeOf: (String) -> IElementType): List<TreeElement> {
      val result = mutableListOf<TreeElement>()
      var start = 0
      while (start < text.length) {
        val isSpace = text[start] == ' '
        var end = start
        while (end < text.length && (text[end] == ' ') == isSpace) end++
        val part = text.substring(start, end)
        result.add(if (isSpace) PsiWhiteSpaceImpl(part) else LeafPsiElement(tokenTypeOf(part), part))
        start = end
      }
      return result
    }
  }
}
