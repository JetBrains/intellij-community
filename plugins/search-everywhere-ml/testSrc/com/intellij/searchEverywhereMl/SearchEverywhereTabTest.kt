package com.intellij.searchEverywhereMl

import com.intellij.openapi.options.advanced.AdvancedSettingBean
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.searchEverywhereMl.SearchEverywhereMlExperiment.ExperimentType.ActiveExperiment
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
internal class SearchEverywhereTabTest {
  private val testRootDisposable by disposableFixture()

  @BeforeEach
  fun setUp() {
    SearchEverywhereMlExperiment.isExperimentalMode = true
  }

  @Test
  fun `test experiment disables ml ranking if it was enabled by default`() {
    val (tab, experimentGroupWithoutMlRanking) = SearchEverywhereTab.findTabWithActiveExperiment { !it.shouldSortByMl } ?: return

    // We will now replace the setting for this tab and set up the prerequisites for the test, which are:
    // 1. The tab has ML enabled by default (via Advanced Settings)
    // 2. The tab has the default setting
    val setting = AdvancedSettingBean().apply {
      id = tab.advancedSettingKey
      defaultValue = "true"
    }
    ExtensionTestUtil.maskExtensions(AdvancedSettingBean.EP_NAME, listOf(setting), testRootDisposable)
    AdvancedSettings.setBoolean(tab.advancedSettingKey, true)

    // Now, we will change the experiment to one that would normally enable ML ranking,
    // and we will check that the ML stays disabled as per the user's setting
    SearchEverywhereMlExperiment.experimentGroupOverride = experimentGroupWithoutMlRanking

    Assertions.assertFalse(tab.isMlRankingEnabled)
  }

  @Test
  fun `test experiment enables ml ranking if it was disabled by default`() {
    val (tab, experimentGroupWithoutMlRanking) = SearchEverywhereTab.findTabWithActiveExperiment { it.shouldSortByMl } ?: return

    // We will now replace the setting for this tab and set up the prerequisites for the test, which are:
    // 1. The tab has ML enabled by default (via Advanced Settings)
    // 2. The tab has the default setting
    val setting = AdvancedSettingBean().apply {
      id = tab.advancedSettingKey
      defaultValue = "false"
    }
    ExtensionTestUtil.maskExtensions(AdvancedSettingBean.EP_NAME, listOf(setting), testRootDisposable)
    AdvancedSettings.setBoolean(tab.advancedSettingKey, false)

    // Now, we will change the experiment to one that would normally enable ML ranking,
    // and we will check that the ML stays disabled as per the user's setting
    SearchEverywhereMlExperiment.experimentGroupOverride = experimentGroupWithoutMlRanking

    Assertions.assertTrue(tab.isMlRankingEnabled)
  }

  @Test
  fun `test experiment does not re-enable ml ranking after it was disabled`() {
    val (tab, experimentGroupWithMlRanking) = SearchEverywhereTab.findTabWithActiveExperiment { it.shouldSortByMl } ?: return

    // We will now replace the setting for this tab and set up the prerequisites for the test, which are:
    // 1. The tab has ML enabled by default (via Advanced Settings)
    // 2. The tab has ML disabled (default value changed) - indicates possible unsatisfaction with the ML ranking
    val setting = AdvancedSettingBean().apply {
      id = tab.advancedSettingKey
      defaultValue = "true"
    }
    ExtensionTestUtil.maskExtensions(AdvancedSettingBean.EP_NAME, listOf(setting), testRootDisposable)
    AdvancedSettings.setBoolean(tab.advancedSettingKey, false)

    // Now, we will change the experiment to one that would normally enable ML ranking,
    // and we will check that the ML stays disabled as per the user's setting
    SearchEverywhereMlExperiment.experimentGroupOverride = experimentGroupWithMlRanking

    Assertions.assertFalse(tab.isMlRankingEnabled)
  }

  private fun SearchEverywhereTab.Companion.findTabWithActiveExperiment(experimentCondition: (ActiveExperiment) -> Boolean): Pair<SearchEverywhereTab.TabWithMlRanking, Int>? {
   return SearchEverywhereTab.tabsWithLogging
     .asSequence()
     .filterIsInstance<SearchEverywhereTab.TabWithMlRanking>()
     .filter { it.isExperimentEnabled }
     .associateWith { tab ->
       tab.experiments.firstNotNullOfOrNull { (groupNumber, experimentType) ->
         if (experimentType is ActiveExperiment && experimentCondition(experimentType)) {
           groupNumber  // The group number of this experiment
         } else {
           null
         }
       }
     }.firstNotNullOfOrNull { (tab, experimentGroupWithMlRanking) ->
       if (experimentGroupWithMlRanking == null) {
         null
       } else {
         tab to experimentGroupWithMlRanking
       }
     }
  }

  @AfterEach
  fun tearDown() {
    SearchEverywhereMlExperiment.experimentGroupOverride = null
  }
}