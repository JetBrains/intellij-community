// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.packaging

import com.jetbrains.python.packaging.toolwindow.PyPackagingToolWindowService.Companion.filterOutInstalledNames
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Search results in the Python Packages Tool Window must not surface a row for a package that
 * is already installed. Normalization follows PEP 503 so `Django` matches `django` and
 * `typing-extensions` matches `typing_extensions`.
 */
internal class PackageSearchDedupTest {

  @Test
  fun `exact name matches of installed packages are dropped`() {
    val installed = setOf("requests")
    assertThat(sequenceOf("flask", "requests", "httpx").filterOutInstalledNames(installed).toList())
      .containsExactly("flask", "httpx")
  }

  @Test
  fun `case differences are collapsed through normalization`() {
    val installed = setOf("django")
    assertThat(sequenceOf("Django", "DJANGO").filterOutInstalledNames(installed).toList())
      .isEmpty()
  }

  @Test
  fun `underscore and hyphen spellings compare equal`() {
    val installed = setOf("typing-extensions")
    assertThat(sequenceOf("typing_extensions", "typing-extensions").filterOutInstalledNames(installed).toList())
      .isEmpty()
  }

  @Test
  fun `dot spelling is also normalized to hyphen`() {
    val installed = setOf("ruamel-yaml")
    assertThat(sequenceOf("ruamel.yaml").filterOutInstalledNames(installed).toList())
      .isEmpty()
  }

  @Test
  fun `empty installed set keeps every hit`() {
    assertThat(sequenceOf("flask", "requests").filterOutInstalledNames(emptySet()).toList())
      .containsExactly("flask", "requests")
  }
}
