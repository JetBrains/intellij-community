// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("PyMlCompletionTestFixtures")

package com.jetbrains.python.fixtures

import com.intellij.codeInsight.completion.ml.ContextFeatureProvider
import com.intellij.codeInsight.completion.ml.ElementFeatureProvider
import com.intellij.codeInsight.completion.ml.MLFeatureValue
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.lang.Language
import com.intellij.openapi.module.Module
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.jetbrains.python.PythonLanguage
import com.jetbrains.python.PythonTestUtil
import com.jetbrains.python.codeInsight.mlcompletion.PyAdapterContextFeatureProvider
import com.jetbrains.python.codeInsight.mlcompletion.PyAdapterElementFeatureProvider
import com.jetbrains.python.codeInsight.mlcompletion.PyContextFeatureProvider
import com.jetbrains.python.codeInsight.mlcompletion.PyElementFeatureProvider
import com.jetbrains.python.codeInsight.mlcompletion.PyMlCompletionHelpers
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Creates a [PyMlCompletionTestFixture] on the module of [moduleFixture], which comes from [pyTestModuleFixture], with
 * the test data in [testDataPath].
 *
 * Declare it as an instance property, so that each test gets its own fixture.
 */
@TestOnly
fun pyMlCompletionFixture(
  moduleFixture: TestFixture<Module>,
  testDataPath: String = PythonTestUtil.getTestDataPath(),
): TestFixture<PyMlCompletionTestFixture> =
  pyTestFixture("pyMlCompletionFixture", moduleFixture, testDataPath, ::PyMlCompletionTestFixture)

/**
 * The ML completion feature checks on a [PyTestFixture]: each check completes `<test name>.py` with the Python
 * feature providers of the ML ranking, and checks the features that they give. Create it with [pyMlCompletionFixture].
 */
@TestOnly
class PyMlCompletionTestFixture internal constructor(fixture: CodeInsightTestFixture, testMethodName: String) :
  PyTestFixture(fixture, testMethodName) {

  fun doContextFeaturesTest(vararg expected: Pair<String, MLFeatureValue>): Unit = doContextFeaturesTest(listOf(*expected), emptyList())

  fun doContextFeaturesTest(expectedDefined: List<Pair<String, MLFeatureValue>>, expectedUndefined: List<String>) {
    doWithInstalledProviders(PyContextFeatureProvider(), PyElementFeatureProvider(), PythonLanguage.INSTANCE) { contextFeaturesProvider, _ ->
      invokeCompletion()
      assertHasFeatures(contextFeaturesProvider.features, expectedDefined)
      assertHasNotFeatures(contextFeaturesProvider.features, expectedUndefined)
    }
  }

  fun doElementFeaturesTest(checks: List<Pair<String, List<Pair<String, MLFeatureValue>>>>) {
    checks.forEach {
      doElementFeaturesTest(it.first, it.second, emptyList())
    }
  }

  fun doElementFeaturesTest(elementToSelect: String, vararg expected: Pair<String, MLFeatureValue>) {
    doElementFeaturesTest(elementToSelect, arrayListOf(*expected), emptyList())
  }

  fun doElementFeaturesTest(
    elementToSelect: String,
    expectedDefined: List<Pair<String, MLFeatureValue>>,
    expectedUndefined: List<String>,
  ) {
    val selector: (LookupElement) -> Boolean = { it.lookupString == elementToSelect }
    doWithInstalledProviders(PyContextFeatureProvider(), PyElementFeatureProvider(), PythonLanguage.INSTANCE) { _, elementFeaturesProvider ->
      invokeCompletion()

      val selected = fixture.lookupElements!!.find(selector)
      assertNotNull(selected)

      val features = elementFeaturesProvider.features[selected]
      assertNotNull(features)
      assertHasFeatures(features!!, expectedDefined)
      assertHasNotFeatures(features, expectedUndefined)
    }
  }

  fun kwId(kw: String): Int = PyMlCompletionHelpers.getKeywordId(kw)!!

  /** Configures `<test name>.py`, and runs the basic completion at its caret. */
  fun invokeCompletion() {
    fixture.configureByFile(getTestName(true) + ".py")
    fixture.completeBasic()
  }

  companion object {
    /** Runs [action] while adapters of [contextFeatureProvider] and [elementFeatureProvider] are registered for [languages]. */
    @JvmStatic
    fun doWithInstalledProviders(
      contextFeatureProvider: ContextFeatureProvider,
      elementFeatureProvider: ElementFeatureProvider,
      vararg languages: Language,
      action: (contextFeaturesProvider: PyAdapterContextFeatureProvider, elementFeaturesProvider: PyAdapterElementFeatureProvider) -> Unit,
    ) {
      val contextFeaturesProvider = PyAdapterContextFeatureProvider(contextFeatureProvider)
      val elementFeaturesProvider = PyAdapterElementFeatureProvider(elementFeatureProvider)
      try {
        for (language in languages) {
          ContextFeatureProvider.EP_NAME.addExplicitExtension(language, contextFeaturesProvider)
          ElementFeatureProvider.EP_NAME.addExplicitExtension(language, elementFeaturesProvider)
        }
        action(contextFeaturesProvider, elementFeaturesProvider)
      }
      finally {
        for (language in languages) {
          ContextFeatureProvider.EP_NAME.removeExplicitExtension(language, contextFeaturesProvider)
          ElementFeatureProvider.EP_NAME.removeExplicitExtension(language, elementFeaturesProvider)
        }
      }
    }

    @JvmStatic
    fun assertHasFeatures(actual: Map<String, MLFeatureValue>, expectedDefined: List<Pair<String, MLFeatureValue>>) {
      for (pair in expectedDefined) {
        assertTrue(actual.containsKey(pair.first), "Assert has feature: ${pair.first}")
        assertEquals(pair.second.toString(), actual[pair.first].toString(), "Check feature value: ${pair.first}")
      }
    }

    @JvmStatic
    fun assertHasNotFeatures(actual: Map<String, MLFeatureValue>, expected: List<String>) {
      for (value in expected) {
        assertFalse(actual.containsKey(value), "Assert has not feature: $value")
      }
    }
  }
}
