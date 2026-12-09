package com.intellij.searchEverywhereMl.ranking.core.model

import com.intellij.internal.ml.DecisionFunction
import com.intellij.internal.ml.FeatureMapper
import com.intellij.openapi.progress.ProgressManager
import com.intellij.platform.searchEverywhere.SeItem
import com.intellij.platform.searchEverywhere.testFramework.SeProvidersTestFixture
import com.intellij.psi.PsiFile
import com.intellij.searchEverywhereMl.ranking.core.features.testFilesFixture
import com.intellij.searchEverywhereMl.ranking.core.rankingModelFixture
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
internal class ExactMatchSearchEverywhereRankingModelTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val testFiles by projectFixture.testFilesFixture()
  private val ranking by projectFixture.rankingModelFixture { model }

  private val nonExactMatchValue = 0.9
  private val exactMatchValue = 0.99
  private val exactMatchWithExtensionValue = 1.0

  private val model = ExactMatchSearchEverywhereRankingModel(
    object : DecisionFunction {
      override fun getFeaturesOrder(): Array<FeatureMapper> {
        return emptyArray()
      }

      override fun getRequiredFeatures(): MutableList<String> {
        return mutableListOf()
      }

      override fun getUnknownFeatures(features: MutableCollection<String>): MutableList<String> {
        return mutableListOf()
      }

      override fun version(): String {
        return ""
      }

      override fun predict(features: DoubleArray?): Double {
        return 1.0
      }
    })

  private fun assertPredictionEquals(expected: MutableMap<String, Double>, searchQuery: String) {
    VfsTestUtil.syncRefresh()
    val foundItems = ranking.filterElements(searchQuery)
    lateinit var rankedElements: Map<SeItem, Double>
    ProgressManager.getInstance().executeNonCancelableSection {
      rankedElements = foundItems.associateWith { ranking.getMlWeight(it, searchQuery, null) }
    }

    assertEquals(rankedElements.size, expected.size, "Not all created items were found")

    // Now let's check the predictions for each file.
    rankedElements.entries.forEach {
      val fileName = (SeProvidersTestFixture.elementOf(it.key) as PsiFile).name
      assertEquals(expected[fileName]!!,
                   it.value,
                   1e-4,
                   "Prediction for $fileName doesn't match expected value for query $searchQuery.")
    }
  }

  fun createFiles(fileNames: Collection<String>) {
    testFiles.module {
      source {
        createPackage("psi.codeStyle") {
          fileNames.forEach { file(it) }
        }
      }
    }
  }

  @Test
  fun `test exact match works case-insensitive when it should`() {
    val files: MutableMap<String, Double> = mutableMapOf(
      "MinusculeMatcher.java" to exactMatchWithExtensionValue,
    )
    createFiles(files.keys)
    assertPredictionEquals(files, "MinusculeMatcher.java")
    assertPredictionEquals(files, "minusculematcher.java")
    assertPredictionEquals(files, "MINUSCULEMATCHER.JAVA")
  }

  @Test
  fun `test exact match works case-sensitive when it should`() {
    val files: MutableMap<String, Double> = mutableMapOf(
      "Minuscules.java" to nonExactMatchValue,
    )
    createFiles(files.keys)
    assertPredictionEquals(files, "MinusculeS.java")
  }

  @Test
  fun `test exact match without extension works`() {
    val files: MutableMap<String, Double> = mutableMapOf(
      "MinusculeMatcher.java" to exactMatchValue,
    )
    createFiles(files.keys)
    assertPredictionEquals(files, "MinusculeMatcher")
    assertPredictionEquals(files, "MinusculeMatcher.ja")
    assertPredictionEquals(files, "MinusculeMatcher.")
  }

  @Test
  fun `test exact match doesn't fire when it shouldn't`() {
    val files: MutableMap<String, Double> = mutableMapOf(
      "MinusculeMatcher.java" to nonExactMatchValue,
    )
    createFiles(files.keys)
    assertPredictionEquals(files, "MinusculeM.java")
    assertPredictionEquals(files, "MinusculeM")
    assertPredictionEquals(files, "Minuscule")
    assertPredictionEquals(files, "MM.java")
    assertPredictionEquals(files, "MM")
  }

  @Test
  fun `test example from IJPL-61971`() {
    val files: MutableMap<String, Double> = mutableMapOf(
      "Pet.java" to exactMatchWithExtensionValue,
    )
    createFiles(files.keys)
    assertPredictionEquals(files, "Pet.java")
    assertPredictionEquals(files, "pet.java")
    assertPredictionEquals(files, "PET.JAVA")
  }

  @Test
  fun `test examples from documentation1`() {
    val files: MutableMap<String, Double> = mutableMapOf(
      "filter.java" to exactMatchValue,
    )
    createFiles(files.keys)
    assertPredictionEquals(files, "filter")
    assertPredictionEquals(files, "Filter")
  }

  @Test
  fun `test examples from documentation2`() {
    val files: MutableMap<String, Double> = mutableMapOf(
      "Filter.java" to exactMatchValue,
    )
    createFiles(files.keys)
    assertPredictionEquals(files, "filter")
  }

  @Test
  fun `test examples from documentation3`() {
    val files: MutableMap<String, Double> = mutableMapOf(
      "FilterSearch.java" to exactMatchValue,
    )
    createFiles(files.keys)
    assertPredictionEquals(files, "filtersearch")
    // assertPredictionEquals(files, "filter_search") // - Is not found by the files tab search filter.
  }

  @Test
  fun `test examples from documentation4`() {
    val files: MutableMap<String, Double> = mutableMapOf(
      "Filters.java" to exactMatchValue,
    )
    createFiles(files.keys)
    assertPredictionEquals(files, "Filters")
  }

  @Test
  fun `test examples from documentation5`() {
    val files: MutableMap<String, Double> = mutableMapOf(
      "FilterS.java" to exactMatchValue,
    )
    createFiles(files.keys)
    assertPredictionEquals(files, "Filters")
  }

  @Test
  fun `test examples from documentation6`() {
    val files: MutableMap<String, Double> = mutableMapOf(
      "filters.java" to nonExactMatchValue,
    )
    createFiles(files.keys)
    assertPredictionEquals(files, "FilterS")
  }
}
