package com.intellij.searchEverywhereMl.ranking.core

import com.intellij.ide.actions.searcheverywhere.SearchEverywhereSpellCheckResult
import com.intellij.openapi.Disposable
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.platform.searchEverywhere.SeItem
import com.intellij.platform.searchEverywhere.SeProviderIdUtils
import com.intellij.platform.searchEverywhere.testFramework.SeProvidersTestFixture
import com.intellij.searchEverywhereMl.ranking.core.features.FeaturesProviderCache
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereElementFeaturesProvider
import com.intellij.searchEverywhereMl.ranking.core.model.SearchEverywhereRankingModel
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Searches for files in [project] with the files provider of Search Everywhere, and ranks the found items with [createModel].
 *
 * The fixture creates the model and the providers at the first use.
 * So a test can create its files before the first search.
 */
internal class RankingModelFixture(
  private val project: Project,
  private val parentDisposable: Disposable,
  createModel: () -> SearchEverywhereRankingModel,
) {
  private val featuresProviders by lazy { SearchEverywhereElementFeaturesProvider.getFeatureProviders() }
  private val model by lazy(createModel)
  private val seProviders by lazy { SeProvidersTestFixture.createBlocking(project, parentDisposable) }

  /** Searches for [searchQuery] in the files provider of Search Everywhere. */
  fun filterElements(searchQuery: String): List<SeItem> {
    return seProviders.searchBlocking(SeProviderIdUtils.FILES_ID, searchQuery)
  }

  fun performSearchFor(searchQuery: String, featuresProviderCache: FeaturesProviderCache? = null): RankingAssertion {
    VfsTestUtil.syncRefresh()
    val foundItems = filterElements(searchQuery)

    lateinit var rankedElements: List<SeItem>
    ProgressManager.getInstance().executeNonCancelableSection {
      rankedElements = foundItems
        .associateWith { getMlWeight(it, searchQuery, featuresProviderCache) }
        .entries
        .sortedByDescending { it.value }
        .map { it.key }
    }

    assert(rankedElements.size > 1) { "Found ${rankedElements.size} which is unsuitable for ranking assertions" }

    return RankingAssertion(rankedElements)
  }

  fun getMlWeight(item: SeItem,
                  searchQuery: String,
                  featuresProviderCache: FeaturesProviderCache?): Double {
    return model.predict(getElementFeatures(item, searchQuery, featuresProviderCache))
  }

  private fun getElementFeatures(foundItem: SeItem,
                                 searchQuery: String,
                                 featuresProviderCache: FeaturesProviderCache?): Map<String, Any?> {
    return featuresProviders.map {
      val features = it.getElementFeatures(foundItem.rawObject, System.currentTimeMillis(), searchQuery, foundItem.weight(),
                                           featuresProviderCache, SearchEverywhereSpellCheckResult.NoCorrection)
      val featuresAsMap = hashMapOf<String, Any?>()
      for (feature in features) {
        featuresAsMap[feature.field.name] = feature.data
      }
      featuresAsMap
    }.fold(emptyMap()) { acc, value -> acc + value }
  }

  @Suppress("unused")
  class RankingAssertion(private val results: List<SeItem>) {
    fun thenAssertElement(element: SeItem) = ElementAssertion(element)

    @Suppress("unused")
    inner class ElementAssertion(private val element: SeItem) {
      fun isWithinTop(n: Int) {
        val errorMessage = "The index of the element is actually ${results.indexOf(element)}, it's not within the top $n."
        val top = n.coerceAtMost(results.size)
        assertTrue(results.subList(0, top).contains(element), errorMessage)
      }

      fun isAtIndex(index: Int) {
        val errorMessage = "The index of the element is actually ${results.indexOf(element)}, not ${index} as expected."
        assertEquals(element, results[index], errorMessage)
      }
    }

    /** Finds the found item whose element matches [predicate]. See [SeProvidersTestFixture.elementOf]. */
    fun findElementAndAssert(predicate: (Any) -> Boolean) = ElementAssertion(results.find { predicate(SeProvidersTestFixture.elementOf(it)) }!!)
  }
}

/** Creates a [RankingModelFixture] for the project of this fixture. The fixture ranks with the model of [createModel]. */
internal fun TestFixture<Project>.rankingModelFixture(createModel: () -> SearchEverywhereRankingModel): TestFixture<RankingModelFixture> =
  testFixture {
    val project = this@rankingModelFixture.init()
    val disposable = Disposer.newDisposable("RankingModelFixture")
    initialized(RankingModelFixture(project, disposable, createModel)) {
      Disposer.dispose(disposable)
    }
  }
