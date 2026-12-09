package com.intellij.searchEverywhereMl.ranking.core.features

import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

@TestApplication
class SearchEverywhereFeatureProvidersTest {

  @Test
  fun `test features from different providers don't intersect`() {
    val featureNameToProvider = hashMapOf<String, SearchEverywhereElementFeaturesProvider>()
    for (provider in SearchEverywhereElementFeaturesProvider.getFeatureProviders()) {
      for (feature in provider.getFeaturesDeclarations()) {
        val name = feature.name
        assertFalse(
          featureNameToProvider.containsKey(name),
          "Feature '${name}' is reported by both " +
          "${featureNameToProvider[name]?.javaClass?.simpleName} and ${provider.javaClass.simpleName} providers"
        )
        featureNameToProvider[name] = provider
      }
    }
  }
}