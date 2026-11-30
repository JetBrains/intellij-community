// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.intelliLang

import com.intellij.patterns.compiler.PatternCompilerImpl
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class DefaultInjectionPlacesCompileTest {
  @Test
  fun `every injection place of the loaded plugins compiles`() {
    val failures = mutableListOf<String>()
    var count = 0
    for (injection in Configuration.getInstance().defaultInjections) {
      for (place in injection.injectionPlaces) {
        val pattern = place.elementPattern as? PatternCompilerImpl.LazyPresentablePattern<*> ?: continue
        count++
        try {
          pattern.compile()
        }
        catch (t: Throwable) {
          failures.add("${injection.displayName}: ${place.text}: $t")
        }
      }
    }
    assertTrue(count > 0)
    assertEquals(emptyList<String>(), failures)
  }
}
