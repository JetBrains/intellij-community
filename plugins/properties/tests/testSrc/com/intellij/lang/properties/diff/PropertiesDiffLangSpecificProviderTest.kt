package com.intellij.lang.properties.diff

import com.intellij.diff.contents.DocumentContentImpl
import com.intellij.diff.fragments.DiffFragmentImpl
import com.intellij.diff.fragments.LineFragment
import com.intellij.diff.fragments.LineFragmentImpl
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.diff.tools.util.base.HighlightPolicy
import com.intellij.diff.tools.util.base.IgnorePolicy
import com.intellij.diff.tools.util.base.TextDiffSettingsHolder
import com.intellij.diff.tools.util.text.SmartTextDiffProvider
import com.intellij.lang.properties.PropertiesFileType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.PluginPathManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.progress.DumbProgressIndicator
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.psi.PsiFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

@TestApplication
@RegistryKey(key = "diff.semantic.highlighting", value = "true")
class PropertiesDiffLangSpecificProviderTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  @TestDisposable
  lateinit var disposable: Disposable

  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
    myFixture.testDataPath = PluginPathManager.getPluginHomePath("properties") + "/tests/testData/diff/languageSpecificChanges"
  }

  @Test
  fun testSpacesBeforeSeparator(): Unit = doTest()

  @Test
  fun testSpacesAfterSeparator(): Unit = doTest()

  @Test
  fun testSpacesBeforeAndAfterSeparator(): Unit = doTest()

  @Test
  fun testChangeKeyValueSeparator(): Unit = doTest()

  @Test
  fun testSpacesInBeginningOfLine(): Unit = doTest()

  @Test
  fun testSpacesInBeginningOfLineKeysOnly(): Unit = doTest()

  @Test
  fun testEscapedCharactersInKey(): Unit = doTest()

  @Test
  fun testSpacesInEndOfLine(): Unit = doTest(
    listOf(
      LineFragmentImpl(0, 1, 0, 1, 0, 4, 0, 8)
    )
  )

  @Test
  fun testSpacesInEndOfLineKeysOnly(): Unit = doTest()

  @Test
  fun testReorderingMixed(): Unit = doTest()

  @Test
  fun testReorderingKeysOnly(): Unit = doTest()

  @Test
  fun testReorderingSimple(): Unit = doTest()

  @Test
  fun testReorderingMultiline(): Unit = doTest()

  @Test
  fun testReorderingMultipleProperties(): Unit = doTest()

  @Test
  fun testReorderingWithNewProperties(): Unit = doTest(
    listOf(
      LineFragmentImpl(1, 2, 2, 3, 12, 24, 24, 38),
      LineFragmentImpl(3, 5, 3, 5, 36, 59, 38, 65),
    )
  )

  @Test
  fun testReorderingWithSingleValueChange(): Unit = doTest(
    listOf(
      LineFragmentImpl(0, 1, 1, 2, 0, 12, 12, 28),
    )
  )

  @Test
  fun testReorderingWithMultipleValueChanges(): Unit = doTest(
    listOf(
      LineFragmentImpl(0, 1, 2, 3, 0, 12, 28, 43),
      LineFragmentImpl(2, 3, 0, 1, 24, 35, 0, 16),
    )
  )

  @Test
  fun testIgnoreEmptyLinesWithProperties(): Unit = doTest()

  @Test
  fun testIgnoreEmptyLinesAddition(): Unit = doTest()

  @Test
  fun testIgnoreEmptyLinesDeletion(): Unit = doTest()

  @Test
  fun testIgnoreEmptyLinesReordering(): Unit = doTest()

  @Test
  fun testDuplicateKeyBefore(): Unit = doTest()

  @Test
  fun testDuplicateKeyAfter(): Unit = doTest()

  @Test
  fun testNewOptionsWithChangesBefore(): Unit = doTest(
    listOf(
      LineFragmentImpl(0, 0, 0, 2, 0, 0, 0, 46),
      LineFragmentImpl(0, 1, 2, 3, 0, 17, 46, 63),
    )
  )

  @Test
  fun testNewOptionsWithChangesAfter(): Unit = doTest(
    listOf(
      LineFragmentImpl(0, 1, 0, 1, 0, 17, 0, 18),
      LineFragmentImpl(1, 1, 1, 3, 17, 17, 18, 63),
    )
  )

  @Test
  fun testNewOptionsWithChangesMixed(): Unit = doTest(
    listOf(
      LineFragmentImpl(0, 0, 0, 2, 0, 0, 0, 46),
      LineFragmentImpl(0, 1, 2, 3, 0, 17, 46, 64),
      LineFragmentImpl(1, 1, 3, 5, 17, 17, 64, 109),
    )
  )

  @Test
  fun testHighlightingByWord(): Unit = doTest(
    expectedLineFragmentList = listOf(
      LineFragmentImpl(1, 2, 0, 1, 12, 23, 0, 16,
                       listOf(
                         DiffFragmentImpl(5, 5, 5, 9),
                         DiffFragmentImpl(11, 11, 15, 16),
                       )),
    ),
    settings = createSettings(HighlightPolicy.BY_WORD)
  )


  @Test
  fun testHighlightingByCharacter(): Unit = doTest(
    expectedLineFragmentList = listOf(
      LineFragmentImpl(1, 2, 0, 1, 12, 23, 0, 15,
                       listOf(
                         DiffFragmentImpl(7, 7, 7, 8),
                         DiffFragmentImpl(11, 11, 12, 15),
                       )),
    ),
    settings = createSettings(HighlightPolicy.BY_CHAR)
  )

  @Test
  fun testHighlightingByWordSplit(): Unit = doTest(
    expectedLineFragmentList = listOf(
      LineFragmentImpl(1, 2, 0, 1, 12, 23, 0, 16,
                       listOf(
                         DiffFragmentImpl(5, 5, 5, 9),
                         DiffFragmentImpl(11, 11, 15, 16),
                       )),
    ),
    settings = createSettings(HighlightPolicy.BY_WORD)
  )

  @Test
  fun testChangeMultiline(): Unit = doTest(
    listOf(
      LineFragmentImpl(0, 1, 0, 1, 0, 23, 0, 29),
      LineFragmentImpl(2, 3, 2, 3, 34, 45, 40, 55),
    )
  )

  @Test
  fun testChangeMultilineWithReorderingNoChange(): Unit = doTest(
    listOf(
      LineFragmentImpl(1, 2, 0, 1, 10,33, 0, 29),
      LineFragmentImpl(4,5, 3, 4, 55, 63, 51, 64),
    )
  )

  @Test
  fun testChangeMultilineWithReorderingWithChange(): Unit = doTest(
    listOf(
      LineFragmentImpl(0,1, 4, 5, 0, 10, 64, 77),
      LineFragmentImpl(1, 2, 0, 1, 10,33, 0, 29),
      LineFragmentImpl(4,5, 3, 4, 55, 63, 51, 64),
    )
  )

  @Test
  fun testIgnoreCommentsHashAddition(): Unit = doTest()

  @Test
  fun testIgnoreCommentsHashDeletion(): Unit = doTest()

  @Test
  fun testIgnoreCommentsExclamationMarkAddition(): Unit = doTest()

  @Test
  fun testIgnoreCommentsExclamationMarkDeletion(): Unit = doTest()

  @Test
  fun testIgnoreCommentsHashReordering(): Unit = doTest()

  @Test
  fun testIgnoreCommentsExclamationMarkReordering(): Unit = doTest()

  @Test
  fun testHashCommentAfterProperty(): Unit = doTest(
    listOf(
      LineFragmentImpl(0, 1, 0, 1, 0, 11, 0, 25),
    )
  )

  @Test
  fun testExclamationMarkCommentAfterProperty(): Unit = doTest(
    listOf(
      LineFragmentImpl(0, 1, 0, 1, 0, 11, 0, 25),
    )
  )

  @Test
  fun testChangesAndAdditionWithMultilineProperty(): Unit = doTest(
    listOf(
      LineFragmentImpl(0, 1, 0, 1, 0, 23, 0, 27),
      LineFragmentImpl(2, 4, 2, 4, 34, 53, 38, 66),
      LineFragmentImpl(4, 4,5,9, 53, 53, 67, 120),
    )
  )

  @Test
  fun testChangesAndDeletionWithMultilineProperty(): Unit = doTest(
    listOf(
      LineFragmentImpl(0, 1, 0, 1, 0, 27, 0, 28),
      LineFragmentImpl(2, 3, 2, 3, 38, 49,  39, 54),
      LineFragmentImpl(5,9, 4, 4, 59, 108, 62, 62),
    )
  )

  @Test
  fun testReorderingWithMultilineProperty(): Unit = doTest(
    listOf(
      LineFragmentImpl(0, 1, 5, 6, 0, 23, 64, 91),
      LineFragmentImpl(3, 4, 8, 9, 45, 54, 113,125),
      LineFragmentImpl(6, 8, 1, 3, 79, 101, 24,54),
    )
  )

  @Test
  fun testPropertyAdditionIgnoreCommentAndBlankLine(): Unit = doTest(
    listOf(
      LineFragmentImpl(1, 1, 4, 5, 12, 12, 24, 43)
    )
  )

  @Test
  fun testPropertyDeletionIgnoreCommentAndBlankLine(): Unit = doTest(
    listOf(
      LineFragmentImpl(4, 5, 1, 1, 24, 43, 12, 12)
    )
  )

  @Test
  fun testKeyRenamingIsAdditionPlusDeletion(): Unit = doTest(
    listOf(
      LineFragmentImpl(0, 2, 0, 0, 0, 32, 0, 0),
      LineFragmentImpl(0, 0, 0, 2, 0, 0, 0, 47),
    )
  )

  private fun doTest(expectedLineFragmentList: List<LineFragment> = emptyList(), settings: TextDiffSettingsHolder.TextDiffSettings = createSettings()): Unit = timeoutRunBlocking {
    val filesList = myFixture.configureByFiles("$testName/before.properties", "$testName/after.properties")
    assertEquals(2, filesList.size)
    val beforeFile = filesList.first()
    val afterFile = filesList.last()

    val request = createDiffRequest(beforeFile, afterFile)

    val settings = settings
    val provider = SmartTextDiffProvider.create(myFixture.project, request, settings, Runnable { }, disposable)

    val result = readAction { provider.compare(beforeFile.text, afterFile.text, DumbProgressIndicator.INSTANCE) }

    if (expectedLineFragmentList.isNotEmpty()) {
      assertNotNull(result)
      assertEquals(expectedLineFragmentList, result)
    } else {
      assertNull(result)
    }
  }

  private fun createSettings(highlightPolicy: HighlightPolicy = HighlightPolicy.BY_LINE): TextDiffSettingsHolder.TextDiffSettings {
    val settings = TextDiffSettingsHolder.TextDiffSettings()
    settings.ignorePolicy = IgnorePolicy.IGNORE_LANGUAGE_SPECIFIC_CHANGES
    settings.highlightPolicy = highlightPolicy
    return settings
  }

  private fun createDiffRequest(
    beforeFile: PsiFile,
    afterFile: PsiFile,
  ): SimpleDiffRequest {
    val beforeDiffContent = DocumentContentImpl(myFixture.project, beforeFile.fileDocument, PropertiesFileType.INSTANCE)
    val afterDiffContent = DocumentContentImpl(myFixture.project, afterFile.fileDocument, PropertiesFileType.INSTANCE)
    val request = SimpleDiffRequest("", beforeDiffContent, afterDiffContent, "", "")
    return request
  }
}