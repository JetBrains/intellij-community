// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.run

import com.intellij.openapi.project.IntelliJProjectUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

@TestApplication
class DevKitJUnitRunnerSelectionPolicyTest {
  private val projectFixture = projectFixture()
  private val project get() = projectFixture.get()

  @AfterEach fun tearDown() {
    IntelliJProjectUtil.markAsIntelliJPlatformProject(project, null)
  }

  @Test fun otherProjectKeepsTheClassRunner() {
    assertThat(DevKitJUnitRunnerSelectionPolicy().isPackageRunnerPreferred(project, null)).isFalse()
  }

  @Test fun intelliJPlatformProjectPrefersThePackageRunner() {
    IntelliJProjectUtil.markAsIntelliJPlatformProject(project, true)
    assertThat(DevKitJUnitRunnerSelectionPolicy().isPackageRunnerPreferred(project, null)).isTrue()
  }
}
