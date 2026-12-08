// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

internal class ImportSettingsFilenameFilterTest {
  @Test fun basics() {
    val filter = ImportSettingsFilenameFilter(setOf("options.xml", "options", ImportSettingsFilenameFilter.SETTINGS_JAR_MARKER))

    assertThat(filter.test("options.xml")).isTrue()
    assertThat(filter.test("options/child.xml")).isTrue()
    assertThat(filter.test("options\\child.xml")).isTrue()
    assertThat(filter.test("other.xml")).isFalse()
    assertThat(filter.test("optionsExtra/child.xml")).isFalse()
    assertThat(filter.test(ImportSettingsFilenameFilter.SETTINGS_JAR_MARKER)).isFalse()
  }
}
