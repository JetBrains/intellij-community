// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit

import com.intellij.idea.TestFor
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.psi.resolve.PyPartialStubMarkersInvalidator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.Test

@TestApplication
@Subsystems.CodeInsight
@Layers.Functional
internal class PyPartialStubMarkersInvalidatorTest {
  private val projectFixture = projectFixture()

  @Test // junit5-skill
  @TestFor(issues = ["PY-94992"])
  fun `subscribe does not fail on a cancelled scope`() {
    val cancelledScope = CoroutineScope(Job().apply { cancel() })
    val invalidator = PyPartialStubMarkersInvalidator(projectFixture.get(), cancelledScope)

    assertThatCode { invalidator.subscribe() }.doesNotThrowAnyException()
  }
}
