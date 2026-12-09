package com.intellij.searchEverywhereMl.ranking.core.features

import com.intellij.ide.bookmark.BookmarksManager
import com.intellij.ide.bookmark.providers.LineBookmarkProvider
import com.intellij.ide.util.gotoByName.DefaultChooseByNameItemProvider
import com.intellij.internal.statistic.eventLog.events.EventField
import com.intellij.psi.PsiFileSystemItem
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereFileFeaturesProvider.Fields.FILETYPE_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereFileFeaturesProvider.Fields.FILETYPE_MATCHES_QUERY_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereFileFeaturesProvider.Fields.IS_BOOKMARK_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereFileFeaturesProvider.Fields.IS_DIRECTORY_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereFileFeaturesProvider.Fields.IS_EXACT_MATCH_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereFileFeaturesProvider.Fields.IS_EXACT_MATCH_WITH_REL_PATH_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereFileFeaturesProvider.Fields.REL_PATH_NAME_FEATURE_TO_FIELD
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Test


@TestApplication
internal class SearchEverywhereFileFeaturesProviderTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val project get() = projectFixture.get()
  private val testFilesFixture = projectFixture.testFilesFixture()
  private val testFiles by testFilesFixture
  private val featuresProvider by projectFixture.featuresProviderFixture(SearchEverywhereFileFeaturesProvider::class.java)
  private val fileFeatures by projectFixture.fileFeaturesFixture(testFilesFixture)

  @Test
  fun testIsDirectory() {
    val directory = with(testFiles) { createTempDirectory().toPsi() }

    featuresProvider.checkThatFeature(IS_DIRECTORY_DATA_KEY)
      .ofElement(directory)
      .isEqualTo(true)
  }

  @Test
  fun testFileIsNotDirectory() {
    featuresProvider.checkThatFeature(IS_DIRECTORY_DATA_KEY)
      .ofElement(fileFeatures.testFile)
      .isEqualTo(false)
  }

  @Test
  fun testFileType() {
    featuresProvider.checkThatFeature(FILETYPE_DATA_KEY)
      .ofElement(fileFeatures.testFile)
      .isEqualTo(fileFeatures.testFile.virtualFile.fileType.name)
  }

  @Test
  fun testIsInFavorites() {
    val addFileToBookmarks = { file: PsiFileSystemItem ->
      val manager = BookmarksManager.getInstance(project)
      val bookmark = LineBookmarkProvider.Util.find(project)?.createBookmark(file.virtualFile)
      if (manager != null && bookmark != null)
        manager.add(bookmark, com.intellij.ide.bookmark.BookmarkType.DEFAULT)
    }

    featuresProvider.checkThatFeature(IS_BOOKMARK_DATA_KEY)
      .ofElement(fileFeatures.testFile)
      .changes(false, true)
      .after { addFileToBookmarks(it) }
  }


  @Test
  fun `test exact match is true when priority is exactly exact match degree`() {
    featuresProvider.checkThatFeature(IS_EXACT_MATCH_DATA_KEY)
      .ofElement(fileFeatures.testFile)
      .withPriority(DefaultChooseByNameItemProvider.EXACT_MATCH_DEGREE)
      .isEqualTo(true)
  }

  @Test
  fun `test exact match is false when only slash is first character of query`() {
    featuresProvider.checkThatFeature(IS_EXACT_MATCH_DATA_KEY)
      .ofElement(fileFeatures.testFile)
      .withPriority(DefaultChooseByNameItemProvider.EXACT_MATCH_DEGREE + 1)
      .withQuery("/${fileFeatures.testFile.virtualFile.name}")
      .isEqualTo(false)
  }

  @Test
  fun `test exact match is true when query starts with slash`() {
    featuresProvider.checkThatFeature(IS_EXACT_MATCH_DATA_KEY)
      .ofElement(fileFeatures.testFile)
      .withPriority(DefaultChooseByNameItemProvider.EXACT_MATCH_DEGREE + 1)
      .withQuery("/${fileFeatures.testFile.virtualFile.parent.name}/${fileFeatures.testFile.virtualFile.name}")
      .isEqualTo(true)
  }

  @Test
  fun `test exact match is true when last slash is not first character of query`() {
    featuresProvider.checkThatFeature(IS_EXACT_MATCH_DATA_KEY)
      .ofElement(fileFeatures.testFile)
      .withPriority(DefaultChooseByNameItemProvider.EXACT_MATCH_DEGREE + 1)
      .withQuery("${fileFeatures.testFile.virtualFile.parent.name.last()}/${fileFeatures.testFile.virtualFile.name}")
      .isEqualTo(true)
  }

  @Test
  fun `test exact match is true when using backslash`() {
    featuresProvider.checkThatFeature(IS_EXACT_MATCH_DATA_KEY)
      .ofElement(fileFeatures.testFile)
      .withPriority(DefaultChooseByNameItemProvider.EXACT_MATCH_DEGREE + 1)
      .withQuery("${fileFeatures.testFile.virtualFile.parent.name.last()}\\${fileFeatures.testFile.virtualFile.name}")
      .isEqualTo(true)
  }

  @Test
  fun `test file type extension matches`() {
    featuresProvider.checkThatFeature(FILETYPE_MATCHES_QUERY_DATA_KEY)
      .ofElement(fileFeatures.testFile)
      .withQuery("unrelated.txt")
      .isEqualTo(true)
  }

  @Test
  fun `test file type extension matches case insensitive`() {
    featuresProvider.checkThatFeature(FILETYPE_MATCHES_QUERY_DATA_KEY)
      .ofElement(fileFeatures.testFile)
      .withQuery("UNRELATED.TXT")
      .isEqualTo(true)
  }
  @Test
  fun `test file type extension doesnt match double extension`() {
    featuresProvider.checkThatFeature(FILETYPE_MATCHES_QUERY_DATA_KEY)
      .ofElement(fileFeatures.testFile)
      .withQuery("test.File")
      .isEqualTo(false)
  }

  @Test
  fun `test exact relative path is true with slash`() {
    featuresProvider.checkThatFeature(IS_EXACT_MATCH_WITH_REL_PATH_DATA_KEY)
      .ofElement(fileFeatures.testFile)
      .withQuery("${fileFeatures.testFile.virtualFile.parent.name}/${fileFeatures.testFile.virtualFile.name}")
      .isEqualTo(true)
  }

  @Test
  fun `test exact relative path is true with back slash`() {
    featuresProvider.checkThatFeature(IS_EXACT_MATCH_WITH_REL_PATH_DATA_KEY)
      .ofElement(fileFeatures.testFile)
      .withQuery("${fileFeatures.testFile.virtualFile.parent.name}\\${fileFeatures.testFile.virtualFile.name}")
      .isEqualTo(true)
  }

  @Test
  fun `test exact relative path is false for just file`() {
    featuresProvider.checkThatFeature(IS_EXACT_MATCH_WITH_REL_PATH_DATA_KEY)
      .ofElement(fileFeatures.testFile)
      .withQuery(fileFeatures.testFile.virtualFile.name)
      .isEqualTo(false)
  }

  @Test
  fun `test relPathPrefixMatchedWordsRelative`() {
    val relativePath = "${fileFeatures.testFile.virtualFile.parent.name}\\${fileFeatures.testFile.virtualFile.name}"
    featuresProvider.checkThatFeature(REL_PATH_NAME_FEATURE_TO_FIELD["prefix_matched_words_relative"]!! as EventField<Double>)
      .ofElement(fileFeatures.testFile)
      .withQuery(relativePath)
      .isEqualTo(1.0)
  }
}
