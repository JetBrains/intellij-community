// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.propertyBased

import com.intellij.java.psi.JavaReparseSamples
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.testFramework.ChildrenReparseTestSupport
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.time.Duration.Companion.minutes

/**
 * Makes random scenarios of replacements and commits in [JavaReparseSamples] with a new seed on each run.
 * `JavaLeafReparseTest` makes the scenarios of the fixed seed in the safe push.
 * A found problem gets a regression test with `ChildrenReparseTestSupport.checkReplacements` in `JavaLeafReparseTest`.
 */
@TestApplication
class JavaReparsePropertyTest {
  private val project: Project get() = projectFixture.get()

  @Test
  fun testRandomReplacementsGiveTheTreeOfAFullParse() = timeoutRunBlocking(15.minutes) {
    withContext(Dispatchers.EDT) {
      val result = JavaReparseSamples.support(project).randomReplacements(JavaReparseSamples.SAMPLES, JavaReparseSamples.CHARS,
                                                                          iterations = 3000, seed = Random.nextLong())
      assertTrue(result.count(ChildrenReparseTestSupport.LEAF) > 0, "no leaf reparse: ${result.kinds}")
    }
  }

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }
}
