// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.InputStream
import java.util.Locale

class DynamicBundleResourceLookupTest {
  @Test
  fun `root locale lookup asks the class loader only for the default bundle`() {
    val loader = RecordingClassLoader(mapOf(DEFAULT_RESOURCE to "value=default"))

    val bundle = DynamicBundle.getResourceBundle(loader, BUNDLE_NAME, Locale.ROOT)

    assertThat(bundle.getString(MESSAGE_KEY)).isEqualTo("default")
    assertThat(loader.requestedResources).containsExactly(DEFAULT_RESOURCE)
  }

  @Test
  fun `localized lookup reads the bundle of the localization folder`() {
    val loader = RecordingClassLoader(mapOf(DEFAULT_RESOURCE to "value=default", JAPANESE_FOLDER_RESOURCE to "value=localized"))

    val bundle = DynamicBundle.getResourceBundle(loader, BUNDLE_NAME, Locale.JAPANESE)

    assertThat(bundle.getString(MESSAGE_KEY)).isEqualTo("localized")
    assertThat(loader.requestedResources).contains(DEFAULT_RESOURCE, JAPANESE_FOLDER_RESOURCE)
  }

  /** Serves [resources] by name and records the name of each requested resource, also when the resource is absent. */
  private class RecordingClassLoader(private val resources: Map<String, String>) : ClassLoader(null) {
    val requestedResources: MutableList<String> = ArrayList()

    override fun getResourceAsStream(name: String): InputStream? {
      requestedResources.add(name)
      return resources.get(name)?.byteInputStream()
    }
  }

  companion object {
    private const val BUNDLE_NAME = "com.intellij.DynamicBundleResourceLookupTestBundle"
    private const val DEFAULT_RESOURCE = "com/intellij/DynamicBundleResourceLookupTestBundle.properties"
    private const val JAPANESE_FOLDER_RESOURCE = "localization/ja/com/intellij/DynamicBundleResourceLookupTestBundle.properties"
    private const val MESSAGE_KEY = "value"
  }
}
