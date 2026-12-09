package com.intellij.searchEverywhereMl.ranking.core

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFileSystemItem
import com.intellij.searchEverywhereMl.SearchEverywhereTab
import com.intellij.searchEverywhereMl.ranking.core.features.testFilesFixture
import com.intellij.searchEverywhereMl.ranking.core.model.SearchEverywhereModelProvider
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Test

@TestApplication
internal class SearchEverywhereFileRankingModelTest {
  private val tab = SearchEverywhereTab.Files

  private val projectFixture = projectFixture(openAfterCreation = true)
  private val testFiles by projectFixture.testFilesFixture()
  private val ranking by projectFixture.rankingModelFixture { SearchEverywhereModelProvider().getModel(tab) }

  @Test
  fun `test exact match appears at the top`() {
    var expectedFile: VirtualFile? = null

    testFiles.module {
      source {
        createPackage("psi.codeStyle") {
          file("MinusculeMatcher.java") { expectedFile = it }
          file("MinusculeMatcherImpl.java")
          file("OtherMinusculeMatcher.java")
        }
      }
    }

    ranking.performSearchFor("codeStyle/MinusculeMatcher.java")
      .findElementAndAssert { (it as PsiFileSystemItem).virtualFile == expectedFile }
      .isAtIndex(0)
  }
}
