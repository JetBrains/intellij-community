package com.intellij.searchEverywhereMl.ranking.core.features

import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereCommonFeaturesProvider.Fields.PRIORITY_DATA_KEY
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Test


@TestApplication
internal class SearchEverywhereCommonFeaturesProviderTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val featuresProvider by projectFixture.featuresProviderFixture(SearchEverywhereCommonFeaturesProvider::class.java)

  @Test
  fun testPriority() {
    val priority = 10101

    featuresProvider.checkThatFeature(PRIORITY_DATA_KEY)
      .ofElement(Any())
      .withPriority(priority)
      .isEqualTo(priority)
  }
}
