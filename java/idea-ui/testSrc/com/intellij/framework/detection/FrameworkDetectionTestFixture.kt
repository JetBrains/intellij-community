// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.framework.detection

import com.intellij.facet.FacetTestFixture
import com.intellij.facet.mock.MockFacetDetector
import com.intellij.facet.mock.MockSubFacetDetector
import com.intellij.framework.detection.impl.FrameworkDetectionManager
import com.intellij.framework.detection.impl.FrameworkDetectionUtil
import com.intellij.openapi.application.EDT
import com.intellij.openapi.roots.PlatformModifiableModelsProvider
import com.intellij.openapi.roots.ui.configuration.DefaultModulesProvider
import com.intellij.openapi.util.Disposer
import com.intellij.platform.testFramework.loadExtensionWithText
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly

/**
 * The framework detection of the project of a [FacetTestFixture] for a framework detection test.
 *
 * For each test, the fixture loads [MockFacetDetector] and [MockSubFacetDetector] as dynamic extensions,
 * and initializes the [FrameworkDetectionManager] of the project. After the test, it disposes the manager data and unloads the detectors.
 *
 * Create it with [frameworkDetectionTestFixture].
 */
@TestOnly
class FrameworkDetectionTestFixture private constructor(val facets: FacetTestFixture) {
  fun setupFrameworks(descriptions: List<DetectedFrameworkDescription>) {
    FrameworkDetectionUtil.setupFrameworks(descriptions, PlatformModifiableModelsProvider(), DefaultModulesProvider(facets.project))
  }

  companion object {
    /**
     * Creates a [FrameworkDetectionTestFixture] for each test. Declare it as an instance field.
     * The test method [testWithoutMockDetectors] gets no mock detectors, so it can load them itself.
     */
    @JvmStatic
    @JvmOverloads
    fun frameworkDetectionTestFixture(
      facetFixture: TestFixture<FacetTestFixture>,
      testWithoutMockDetectors: String? = null,
    ): TestFixture<FrameworkDetectionTestFixture> = testFixture("frameworkDetectionTestFixture") { context ->
      val facets = facetFixture.init()
      val detectorsDisposable = Disposer.newDisposable("frameworkDetectionTestFixture")
      if (context.extensionContext.requiredTestMethod.name != testWithoutMockDetectors) {
        withContext(Dispatchers.EDT) {
          Disposer.register(detectorsDisposable, loadExtensionWithText("<framework.detector implementation=\"${MockFacetDetector::class.java.name}\"/>"))
          Disposer.register(detectorsDisposable, loadExtensionWithText("<framework.detector implementation=\"${MockSubFacetDetector::class.java.name}\"/>"))
        }
      }
      val manager = FrameworkDetectionManager.getInstance(facets.project)
      manager.doInitialize()
      initialized(FrameworkDetectionTestFixture(facets)) {
        try {
          manager.doDispose()
        }
        finally {
          withContext(Dispatchers.EDT) {
            Disposer.dispose(detectorsDisposable)
          }
        }
      }
    }
  }
}
