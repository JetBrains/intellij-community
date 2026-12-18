// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl

import com.intellij.diagnostic.PluginException
import com.intellij.lang.ASTNode
import com.intellij.lang.FileASTNode
import com.intellij.lang.Language
import com.intellij.mock.MockProject
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.UnknownFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.util.Disposer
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
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.runInEdtAndWait
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CountDownLatch

/**
 * The guards of the platform around a range reparse of [IReparseableChildrenElementType].
 * A failure of the type costs the range reparse only. The safe points of a type are checked against its parser.
 * A sample of the range reparses is replayed from the texts of the file on a background thread.
 * The first two cases use a type on a tree of plain tokens, so they need no language. The replay uses a JSON file.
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

  @Test
  fun testNoSafePointNearTheChangeRefusesTheRangeReparseAfterABoundedWalk() = runInEdtAndWait {
    // After `e`, no child is a safe point, as after an error element of a JSON container. Only the closing `}` is one.
    var calls = 0
    val type = FakeContainerType(isSafePoint = { calls++; !it.startsWith("x") }, declares = { true })
    val (holder, newText, changedRange) = changeFarFromTheStart(type)
    calls = 0
    val result = BlockSupportImpl.reparseIncrementally(holder, holder.treeElement, changedRange, newText, false)
    assertNull(result, "the range reparse and the node reparse of the container")
    assertTrue(calls <= SAFE_POINT_WALK_LIMIT) { "the walks to the safe points must stop at the limit, but isSafePoint ran $calls times" }
  }

  @Test
  fun testSafePointsNearTheChangeKeepTheRangeReparseOfALargeContainer() = runInEdtAndWait {
    var calls = 0
    val type = FakeContainerType(isSafePoint = { calls++; true }, declares = { true })
    val (holder, newText, changedRange) = changeFarFromTheStart(type)
    calls = 0
    val result = BlockSupportImpl.reparseIncrementally(holder, holder.treeElement, changedRange, newText, false)
    val range = assertInstanceOf(NodeReparse.RangeReplaced::class.java, result)
    // The char before the change is the space after `x149`, so the range starts at `x149`.
    assertEquals("x149", range.firstOldChild.text)
    assertTrue(calls in 1..SAFE_POINT_WALK_LIMIT) { "isSafePoint ran $calls times" }
  }

  /**
   * A container of 200 tokens after `a b e`. The change renames the token `x150`.
   * A dummy holder has no copy for the full parse of the unit test oracle, so the reparse runs without the oracle.
   */
  private fun changeFarFromTheStart(type: FakeContainerType): Triple<DummyHolder, String, TextRange> {
    val oldText = "a b e " + (1..200).joinToString(" ") { "x$it" } + " }"
    val (holder, _) = tree(type, oldText)
    val offset = oldText.indexOf("x150 ")
    return Triple(holder, oldText.replaceRange(offset, offset + 1, "y"), TextRange(offset, offset + 1))
  }

  @Test
  fun testReplayOfARangeReparseOnABackgroundThreadMatchesTheFullParse() {
    val oldText = "{\"a\": 1, \"b\": 2, \"c\": 3}"
    val newText = "{\"a\": 1, \"b\": 2, \"k\": 0, \"c\": 3}"
    assertInstanceOf(RangeReparseSampling.Replay.Match::class.java, replay(oldText, newText, newText))
  }

  @Test
  fun testReplayReportsATreeThatDiffersFromTheFullParse() {
    // The replayed range starts at the property before the change. The second text also renames `a` before the range,
    // so the merged tree keeps `a` while the full parse has `z`.
    val oldText = "{\"a\": 1, \"b\": 2, \"c\": 3}"
    val newText = "{\"a\": 1, \"b\": 2, \"k\": 0, \"c\": 3}"
    val replay = replay(oldText, newText, newText.replace("\"a\"", "\"z\""))
    val mismatch = assertInstanceOf(RangeReparseSampling.Replay.Mismatch::class.java, replay)
    assertTrue(mismatch.message.contains("differs from a full parse"), mismatch.message)
  }

  @Test
  fun testReplayOfAChangeWithoutARangeReparseComparesNothing() {
    val oldText = "{\"a\": 1}"
    val newText = "[\"a\", 1]"
    assertInstanceOf(RangeReparseSampling.Replay.NoRangeReparse::class.java, replay(oldText, newText, newText))
  }

  @Test
  fun testWriteActionCancelsTheReplayAndTheReplayDoesNotRestart() {
    val oldText = "{\"a\": 1, \"b\": 2, \"c\": 3}"
    val newText = "{\"a\": 1, \"b\": 2, \"k\": 0, \"c\": 3}"
    assertInstanceOf(RangeReparseSampling.Replay.Canceled::class.java, replay(oldText, newText, newText, inWriteAction = true))
  }

  @Test
  fun testUnitTestSamplesNoRangeReparseWithoutTheRegistryKey() {
    // A test application is internal, but the replay would add parses to the measured runs of a performance test.
    assertEquals(0, RangeReparseSampling.every())
  }

  @Test
  fun testNoSamplingServiceForAProjectWithoutServices() {
    val disposable = Disposer.newDisposable()
    try {
      assertNull(RangeReparseSampling.getInstance(MockProject(null, disposable)))
    }
    finally {
      Disposer.dispose(disposable)
    }
  }

  @Test
  fun testNoSamplingServiceForADisposedProject(@TempDir path: Path) = timeoutRunBlocking {
    val projectManager = ProjectManagerEx.getInstanceEx()
    val project = projectManager.newProjectAsync(path, createTestOpenProjectOptions())
    try {
      assertNotNull(RangeReparseSampling.getInstance(project), "a project with the service")
    }
    finally {
      projectManager.forceCloseProjectAsync(project, save = false)
    }
    assertTrue(project.isDisposed)
    assertNull(RangeReparseSampling.getInstance(project), "a disposed project")
  }

  /**
   * Replays the change from [oldText] to [newText] of a JSON file on a background thread.
   * It compares the result with a full parse of [fullParseText]. The replay takes its own read action.
   * With [inWriteAction], a write action runs on the EDT during the replay.
   */
  private fun replay(oldText: String, newText: String, fullParseText: String, inWriteAction: Boolean = false): RangeReparseSampling.Replay {
    val jsonFileType = FileTypeManager.getInstance().getFileTypeByExtension("json")
    check(jsonFileType !is UnknownFileType) { "the JSON plugin is not loaded" }
    val file = ReadAction.compute<PsiFileImpl, RuntimeException> {
      PsiManager.getInstance(project).findFile(LightVirtualFile("a.json", jsonFileType, oldText)) as PsiFileImpl
    }
    val (node, changedRange) = ReadAction.compute<Pair<FileASTNode, TextRange>, RuntimeException> {
      val node = file.node
      node to ChangedPsiRangeUtil.getChangedPsiRange(file, file.treeElement!!, newText)!!
    }
    val writeStarted = CountDownLatch(1)
    val writeRelease = CountDownLatch(1)
    if (inWriteAction) {
      ApplicationManager.getApplication().invokeLater({
        runWriteAction {
          writeStarted.countDown()
          writeRelease.await()
        }
      }, ModalityState.any())
      writeStarted.await()
    }
    try {
      return timeoutRunBlocking(context = Dispatchers.Default) {
        RangeReparseSampling.replay(file, node, oldText, fullParseText, changedRange)
      }
    }
    finally {
      writeRelease.countDown()
    }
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
