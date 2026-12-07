package com.intellij.lang.properties.merge

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.fragments.MergeLineFragment
import com.intellij.diff.fragments.MergeLineFragmentImpl
import com.intellij.diff.merge.LangSpecificMergeConflictResolverWrapper
import com.intellij.diff.merge.MergeModelBase
import com.intellij.diff.merge.TextMergeChange
import com.intellij.diff.tools.util.text.LineOffsets
import com.intellij.diff.tools.util.text.LineOffsetsUtil
import com.intellij.diff.util.LineRange
import com.intellij.diff.util.MergeConflictType
import com.intellij.diff.util.ThreeSide
import com.intellij.lang.properties.psi.codeStyle.PropertiesCodeStyleSettings
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PluginPathManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.UndoConfirmationPolicy
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.LineTokenizer
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.containers.ContainerUtil
import it.unimi.dsi.fastutil.ints.IntList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo


@TestApplication
@RegistryKey(key = "semantic.merge.conflict.resolution", value = "true")
class PropertiesMergeConflictResolverTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  private val project: Project get() = myFixture.project

  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
    myFixture.testDataPath = PluginPathManager.getPluginHomePath("properties") + "/tests/testData/merge/conflictResolver/"
  }

  @Test
  fun testSimpleMerge(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 1, 0, 0, 0, 1, true)
    )
  )

  @Test
  fun testSimpleMergeKeysOnly(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 1, 0, 0, 0, 1, true)
    )
  )

  @Test
  fun testMergeWithSameKey(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 2, 0, 0, 0, 2, true),
    )
  )

  @Test
  fun testDoNotMergeIncompatibleChangeLeft(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 2, 0, 1, 0, 1, false),
    )
  )

  @Test
  fun testDoNotMergeIncompatibleChangeRight(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 1, 0, 1, 0, 2, false),
    )
  )

  @Test
  fun testHashCommentsSupported(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 2, 0, 0, 0, 1, true)
    )
  )

  @Test
  fun testCommentsInDifferentChunksLeft(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 2, 0, 0, 0, 1, true),
      MergeLineFragmentWithMetaData.create(3, 4, 0, 0, 2, 3, true)
    )
  )

  @Test
  fun testCommentsInDifferentChunksRight(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 1, 0, 0, 0, 2, true),
      MergeLineFragmentWithMetaData.create(2, 3, 0, 0, 3, 4, true)
    )
  )

  @Test
  fun testMergeLeftSideOnly(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 2, 0, 0, 0, 2, true)
    )
  )

  @Test
  fun testMergeRightSideOnly(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 2, 0, 0, 0, 2, true)
    )
  )

  @Test
  fun testExclamationCommentsSupported(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 2, 0, 0, 0, 1, true)
    )
  )

  @Test
  fun testMultipleConflicts(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 1, 0, 0, 0, 1, true),
      MergeLineFragmentWithMetaData.create(2, 3, 1, 1, 2, 3, true),
    ))

  @Test
  fun testChangeInMultilinePropertyIsIgnored(): Unit = doTest(listOf(
    MergeLineFragmentWithMetaData.create(1, 2, 1, 2, 1, 2, false),
    MergeLineFragmentWithMetaData.create(3, 4, 3, 4, 3, 4, false),
  )
  )

  @Test
  fun testSortsProperties(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 2, 0, 0, 0, 2, true),
    )
  )

  @Test
  fun testOuterDuplicatesLeftToRight(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 1, 0, 0, 0, 1, false),
      MergeLineFragmentWithMetaData.create(2, 3, 1, 1, 2, 3, true),
    )
  )

  @Test
  fun testOuterDuplicatesRightToLeft(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 1, 0, 0, 0, 1, false),
      MergeLineFragmentWithMetaData.create(2, 3, 1, 1, 2, 3, true),
    )
  )

  @Test
  fun testSortsPropertiesKeysOnly(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 2, 0, 0, 0, 2, true),
    )
  )

  @Test
  fun testIgnoreEmptyLines(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 3, 0, 0, 0, 4, true),
    )
  )

  @Test
  fun testMergeWithMultilineProperties(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 3, 0, 0, 0, 3, true),
    )
  )

  @Test
  fun testIgnoreSpacesAroundKey(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 1, 0, 0, 0, 1, true),
    )
  )

  @Test
  fun testIgnoreSpacesAroundDelimiter(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 1, 0, 0, 0, 1, true),
    )
  )

  @Test
  fun testIgnoreUnescapedKey(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 3, 0, 0, 0, 1, true),
    )
  )

  @Test
  fun testIgnoreUnescapedValue(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 1, 0, 0, 0, 3, true),
    )
  )

  @Test
  fun testRespectSpacesInTheEndOfLine(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 1, 0, 0, 0, 1, false),
    )
  )

  @Test
  fun testIgnoreSpacesInTheEndOfLineKeysOnly(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 1, 0, 0, 0, 1, true),
    )
  )

  @Test
  fun testIgnoreDelimiters(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 1, 0, 0, 0, 1, true),
    )
  )

  @Test
  fun testDoNotMergeWithSplitedComment(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 4, 0, 0, 0, 1, false),
    )
  )

  @Test
  fun testDoNotMergeWithSplitedCommentAfterProperty(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(1, 5, 1, 1, 1, 1, false),
    )
  )

  @Test
  fun testMergeWithCommentAndSpaces(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 4, 0, 0, 0, 1, true),
    )
  )

  @Test
  fun testMergeWithCommentAndSpacesAfterProperty(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(1, 5, 1, 1, 1, 2, true),
    )
  )

  @Test
  fun testDoNotMergeDifferentComment(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 2, 0, 0, 0, 2, false),
    )
  )

  @Test
  fun testMergeWithEmptyCommentLeft(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 1, 0, 0, 0, 2, true),
    )
  )

  @Test
  fun testMergeWithEmptyCommentRight(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 2, 0, 0, 0, 1, true),
    )
  )

  @Test
  fun testDoNotMergePartiallyModifiedComment(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(1, 3, 0, 0, 0, 3, false),
    )
  )

  @Test
  fun testMergeWithCommentKeysOnly(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 2, 0, 0, 0, 2, true),
    )
  )

  @Test
  fun testDoNotMergeWithInconsistentCommentLeft(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 2, 0, 2, 0, 1, false),
    )
  )

  @Test
  fun testDoNotMergeWithInconsistentCommentRight(): Unit = doTest(
    listOf(
      MergeLineFragmentWithMetaData.create(0, 1, 0, 2, 0, 2, false),
    )
  )

  @Test
  fun testMergingRespectsCodeStyleSettings() {
    val settings = PropertiesCodeStyleSettings.getInstance(project)
    val oldDelimiterCode = settings.KEY_VALUE_DELIMITER_CODE
    val keepSpaces = settings.SPACES_AROUND_KEY_VALUE_DELIMITER
    try {
      settings.KEY_VALUE_DELIMITER_CODE = 1
      settings.SPACES_AROUND_KEY_VALUE_DELIMITER = true
      doTest(
        listOf(
          MergeLineFragmentWithMetaData.create(0, 1, 0, 0, 0, 1, true),
        )
      )
    } finally {
      settings.KEY_VALUE_DELIMITER_CODE = oldDelimiterCode
      settings.SPACES_AROUND_KEY_VALUE_DELIMITER = keepSpaces
    }
  }

  @Test
  fun testRecomputeAfterResultShrinks(): Unit = timeoutRunBlocking {
    val fragmentWithMetaDataList = listOf(
      MergeLineFragmentWithMetaData.create(1, 2, 1, 1, 1, 2, true),
      MergeLineFragmentWithMetaData.create(7, 8, 6, 7, 7, 8, false),
    )
    val fileList = configureFiles()
    val resultDocument = readAction { fileList[1].fileDocument }
    val model = withContext(Dispatchers.EDT) { MockMergeThreeSideModel(project, resultDocument, fragmentWithMetaDataList) }
    try {
      val resolver = createResolver(fileList, fragmentWithMetaDataList)

      // Remove "third=3" and "fourth=4", so the result has fewer lines than the base end line of the second conflict.
      WriteCommandAction.runWriteCommandAction(project) {
        resultDocument.deleteString(resultDocument.getLineStartOffset(2), resultDocument.getLineStartOffset(4))
      }
      val errorList = ContainerUtil.createConcurrentList<Throwable>()
      withContext(Dispatchers.EDT) {
        PsiDocumentManager.getInstance(project).commitDocument(resultDocument)

        val changeList = fragmentWithMetaDataList.mapIndexed { index, fragmentMetaData ->
          TextMergeChange(index, false, fragmentMetaData.fragment, MergeConflictType(MergeConflictType.Type.CONFLICT, true, true, null), model)
        }
        var isRecomputed = false
        LoggedErrorProcessor.executeWith<Throwable>(object : LoggedErrorProcessor() {
          override fun processError(category: String, message: String, details: Array<String>, t: Throwable?): Set<Action> {
            errorList.add(t ?: AssertionError(message))
            return Action.NONE
          }
        }) {
          resolver.updateHighlighting(fileList, changeList, emptyMap(), scheduleRediff = { isRecomputed = true })
          PlatformTestUtil.waitWithEventsDispatching("The recompute did not finish", { isRecomputed || errorList.isNotEmpty() }, 10)
        }
      }

      errorList.firstOrNull()?.let { throw it }
      assertTrue(resolver.canResolveConflictSemantically(0))
      assertFalse(resolver.canResolveConflictSemantically(1))
    }
    finally {
      disposeOnEdt(model)
    }
  }

  private fun doTest(fragmentWithMetaDataList: List<MergeLineFragmentWithMetaData> = emptyList()): Unit = timeoutRunBlocking {
    val fileList = configureFiles()

    val baseFile = fileList[1]
    val baseDocument = readAction { baseFile.fileDocument }
    val model = withContext(Dispatchers.EDT) { MockMergeThreeSideModel(project, baseDocument, fragmentWithMetaDataList) }
    try {
      val resolver = createResolver(fileList, fragmentWithMetaDataList)

      fragmentWithMetaDataList.forEachIndexed { index, fragmentMetaData ->
        assertEquals(fragmentMetaData.canResolve, resolver.canResolveConflictSemantically(index))
        if (fragmentMetaData.canResolve) {
          withContext(Dispatchers.EDT) {
            modifyDocumentWithChange(resolver, model, index)
          }
        }
      }

      withContext(Dispatchers.EDT) {
        myFixture.openFileInEditor(baseFile.virtualFile)
      }
      myFixture.checkResultByFile("${testName}/result.properties")
    }
    finally {
      disposeOnEdt(model)
    }
  }

  private suspend fun disposeOnEdt(model: MockMergeThreeSideModel) {
    withContext(NonCancellable + Dispatchers.EDT) {
      Disposer.dispose(model)
    }
  }

  private fun configureFiles(): List<PsiFile> {
    val prefix = testName
    return myFixture.configureByFiles("$prefix/left.properties", "$prefix/base.properties", "$prefix/right.properties").toList()
  }

  private suspend fun createResolver(
    fileList: List<PsiFile>,
    fragmentWithMetaDataList: List<MergeLineFragmentWithMetaData>,
  ): LangSpecificMergeConflictResolverWrapper {
    val diffContentFactory = DiffContentFactory.getInstance()

    val diffContentList = readAction {
      fileList.map {
        diffContentFactory.create(it.project, it.fileDocument, it.fileType)
      }
    }

    val resolver = LangSpecificMergeConflictResolverWrapper(project, diffContentList)
    val lineOffsets: List<LineOffsets> = readAction { fileList.map { file -> LineOffsetsUtil.create(file.fileDocument) } }

    resolver.init(lineOffsets, fragmentWithMetaDataList.map { it.fragment }, fileList)
    return resolver
  }

  private fun modifyDocumentWithChange(
    resolver: LangSpecificMergeConflictResolverWrapper,
    model: MockMergeThreeSideModel,
    index: Int,
  ) {
    val newContent = resolver.getResolvedConflictContent(index)
    assertNotNull(newContent)

    val newContentLines: Array<String> = LineTokenizer.tokenize(newContent, false)
    model.executeMergeCommand(null, null, UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION, false, IntList.of(index)) {
      model.replaceChange(index, newContentLines.toList())
    }
  }

  private data class MergeLineFragmentWithMetaData(val fragment: MergeLineFragment, val canResolve: Boolean) {
    companion object {
      fun create(startLine1: Int, endLine1: Int, startLine2: Int, endLine2: Int, startLine3: Int, endLine3: Int, canResolve: Boolean): MergeLineFragmentWithMetaData {
        return MergeLineFragmentWithMetaData(
          MergeLineFragmentImpl(startLine1, endLine1, startLine2, endLine2, startLine3, endLine3),
          canResolve
        )
      }
    }
  }

  private class MockMergeThreeSideModel(project: Project, document: Document, changeList: List<MergeLineFragmentWithMetaData>) : MergeModelBase<TextMergeChange.State>(project, document) {
    init {
      setChanges(
        changeList.map { LineRange(it.fragment.getStartLine(ThreeSide.BASE), it.fragment.getEndLine(ThreeSide.BASE)) }
      )
    }

    override fun onChangeUpdated(index: Int) = Unit

    override fun storeChangeState(index: Int): TextMergeChange.State = TextMergeChange.State(0,0,0, false, false, false, false)
  }
}