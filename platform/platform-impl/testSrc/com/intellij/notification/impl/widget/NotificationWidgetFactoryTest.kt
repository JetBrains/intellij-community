// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.notification.impl.widget

import com.intellij.notification.impl.NotificationsLogPopup
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
class NotificationWidgetFactoryTest {
  @Test
  fun `the widget is hidden while the stripes show`() {
    assertThat(NotificationWidgetFactory.isAvailable()).isFalse()
  }

  @Test
  @RegistryKey(key = NotificationsLogPopup.REGISTRY_KEY, value = "true")
  fun `the status bar popup shows the widget`() {
    assertThat(NotificationWidgetFactory.isAvailable()).isTrue()
  }
}
