// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.alsoWin.pyproject.model

import com.intellij.idea.TestFor
import com.intellij.python.pyproject.model.internal.workspaceBridge.PyProjectTomlDependencyTracker
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.Test

/**
 * [PY-94992](https://youtrack.jetbrains.com/issue/PY-94992): the tracker is created lazily, also while the project closes.
 * Its scope is then complete already, and the creation must not fail.
 */
@TestFor(issues = ["PY-94992"])
@TestApplication
internal class PyProjectTomlDependencyTrackerTest {
  private val projectFixture = projectFixture()

  @Test
  fun `the tracker of a closing project does not fail`() {
    val cancelledScope = CoroutineScope(Job().apply { cancel() })

    assertThatCode { PyProjectTomlDependencyTracker(projectFixture.get(), cancelledScope) }.doesNotThrowAnyException()
  }
}
