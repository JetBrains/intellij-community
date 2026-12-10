// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.textmate

import com.intellij.openapi.application.EDT
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.plugins.textmate.configuration.TextMatePersistentBundle
import org.jetbrains.plugins.textmate.configuration.TextMateUserBundlesSettings

/**
 * The bundles that [textMateBundlesFixture] loads when a test names no bundles.
 */
@JvmField
val DEFAULT_TEXTMATE_TEST_BUNDLES: Set<String> =
  setOf(TestUtil.MARKDOWN_TEXTMATE, TestUtil.HTML, TestUtil.LATEX, TestUtil.PHP, TestUtil.BAT, TestUtil.JAVASCRIPT)

/**
 * The directory of the test data of the TextMate tests.
 */
@JvmField
val TEXTMATE_TEST_DATA_PATH: String = PlatformTestUtil.getCommunityPath() + "/plugins/textmate/tests/testData"

/**
 * Loads the [bundleNames] bundles for a test and disables the built-in bundles.
 * At the teardown, the fixture removes the bundles from the settings and enables the built-in bundles again.
 *
 * Some bundles are hacked, so that the TextMate plugin handles a file type that has native support.
 * For example, the PHP bundle has the extension `php_hack`. Use the hacked extensions in a test.
 */
@TestOnly
@JvmOverloads
fun textMateBundlesFixture(bundleNames: Set<String> = DEFAULT_TEXTMATE_TEST_BUNDLES): TestFixture<Unit> =
  testFixture("textMateBundlesFixture") {
    val disposable = Disposer.newDisposable("textMateBundlesFixture")
    val settings = checkNotNull(TextMateUserBundlesSettings.getInstance())
    val enabledBundles = settings.bundles.values.mapTo(HashSet()) { it.name }
    if (bundleNames != enabledBundles) {
      val bundles = HashMap<String, TextMatePersistentBundle>()
      for (bundleName in bundleNames) {
        val path = TestUtilMultiplatform.getBundleDirectoryPath(bundleName)
        bundles[FileUtil.toSystemIndependentName(path)] = TextMatePersistentBundle(bundleName, true)
      }
      settings.setBundlesConfig(bundles)
      (TextMateService.getInstance() as TextMateServiceImpl).disableBuiltinBundles(disposable)
      withContext(Dispatchers.EDT) {
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      }
    }
    initialized(Unit) {
      try {
        TextMateUserBundlesSettings.getInstance()!!.setBundlesConfig(emptyMap())
        withContext(Dispatchers.EDT) {
          PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        }
      }
      finally {
        Disposer.dispose(disposable)
      }
    }
  }
