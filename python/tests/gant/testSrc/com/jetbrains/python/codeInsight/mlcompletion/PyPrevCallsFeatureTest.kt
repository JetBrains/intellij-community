// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.codeInsight.mlcompletion

import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PythonLanguage
import com.jetbrains.python.PythonTestUtil
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.mlcompletion.prev2calls.PrevCallsModelsProviderService
import com.jetbrains.python.fixtures.PyMlCompletionTestFixture.Companion.doWithInstalledProviders
import com.jetbrains.python.fixtures.pyMlCompletionFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/codeInsight/mlcompletion/prev2calls")
@Subsystems.CodeInsight
@Layers.Functional
class PyPrevCallsFeatureTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val ml by pyMlCompletionFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/codeInsight/mlcompletion/prev2calls")

  @Test
  fun testHaveOsModel() {
    PrevCallsModelsProviderService.instance.haveModelForQualifier("os")
    PrevCallsModelsProviderService.instance.haveModelForQualifier("os.path")
  }

  @Test
  fun testOsPathPrimaryWeight(): Unit = checkFeaturesPresence("os", "path",
                                                        listOf("prev_2_calls_primary_weight"),
                                                        listOf("prev_2_calls_weight_empty_prev_calls",
                                                               "prev_2_calls_weight_secondary_two_calls",
                                                               "prev_2_calls_weight_one_call"))

  @Test
  fun testOsPathEmptyPrevCallsWeight(): Unit = checkFeaturesPresence("os", "path",
                          listOf("prev_2_calls_weight_empty_prev_calls"),
                          listOf("prev_2_calls_primary_weight",
                                 "prev_2_calls_weight_secondary_two_calls",
                                 "prev_2_calls_weight_one_call"))

  @Test
  fun testOsMakedirsPathPrimaryWeight(): Unit = checkFeaturesPresence("os", "path",
                                                                listOf("prev_2_calls_primary_weight"),
                                                                listOf("prev_2_calls_weight_one_call",
                                                                      "prev_2_calls_weight_secondary_two_calls",
                                                                      "prev_2_calls_weight_empty_prev_calls"))

  @Test
  fun testOsMakedirsPathOneCallWeight(): Unit = checkFeaturesPresence("os", "path",
                                                                listOf("prev_2_calls_weight_one_call"),
                                                                listOf("prev_2_calls_primary_weight",
                                                                       "prev_2_calls_weight_secondary_two_calls",
                                                                       "prev_2_calls_weight_empty_prev_calls"))

  @Test
  fun testOsEnvironGet(): Unit = checkFeaturesPresence("os.environ", "get",
                                                 listOf("prev_2_calls_primary_weight"),
                                                 listOf("prev_2_calls_weight_one_call",
                                                                       "prev_2_calls_weight_secondary_two_calls",
                                                                       "prev_2_calls_weight_empty_prev_calls"))

  @Test
  fun testSysStdinReadlineRstrip(): Unit = checkFeaturesPresence("sys.stdin.readline", "rstrip",
                                                 listOf("prev_2_calls_primary_weight"),
                                                 listOf("prev_2_calls_weight_one_call",
                                                        "prev_2_calls_weight_secondary_two_calls",
                                                        "prev_2_calls_weight_empty_prev_calls"))

  @Test
  fun testSysStdinReadlinesIter(): Unit = checkFeaturesPresence("sys.stdin", "readlines",
                                                           listOf("prev_2_calls_primary_weight"),
                                                           listOf("prev_2_calls_weight_one_call",
                                                                  "prev_2_calls_weight_secondary_two_calls",
                                                                  "prev_2_calls_weight_empty_prev_calls"))

  @Test
  fun testOsEnvironGetStartsWithCond(): Unit = checkFeaturesPresence("os.environ.get", "startswith",
                                                               listOf("prev_2_calls_primary_weight"),
                                                               listOf("prev_2_calls_weight_one_call",
                                                                      "prev_2_calls_weight_secondary_two_calls",
                                                                      "prev_2_calls_weight_empty_prev_calls"))

  private fun checkFeaturesPresence(moduleName: String,
                                    elementName: String,
                                    expectedFeatures: List<String>,
                                    notExpectedFeatures: List<String>) {
    assertTrue(PrevCallsModelsProviderService.instance.haveModelForQualifier(moduleName))

    doWithInstalledProviders(PyContextFeatureProvider(), PyElementFeatureProvider(), PythonLanguage.INSTANCE) { _, elementFeaturesProvider ->
      ml.invokeCompletion()

      val selected = ml.fixture.lookupElements!!.find { it.lookupString == elementName }
      assertNotNull(selected)

      val features = elementFeaturesProvider.features[selected]
      assertNotNull(features)

      for (feature in expectedFeatures) {
        assertTrue(features!!.containsKey(feature))
      }

      for (feature in notExpectedFeatures) {
        assertFalse(features!!.containsKey(feature))
      }
    }
  }
}