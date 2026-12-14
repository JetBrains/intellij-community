// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.notification.impl

import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
class NotificationsToolWindowFactoryTest {
  private val project by projectFixture()

  @Test
  fun `the tool window is available by default`() {
    assertThat(NotificationsToolWindowFactory().shouldBeAvailable(project)).isTrue()
  }

  @Test
  @RegistryKey(key = NotificationsLogPopup.REGISTRY_KEY, value = "true")
  fun `the status bar popup removes the stripe button`() {
    assertThat(NotificationsToolWindowFactory().shouldBeAvailable(project)).isFalse()
  }
}
