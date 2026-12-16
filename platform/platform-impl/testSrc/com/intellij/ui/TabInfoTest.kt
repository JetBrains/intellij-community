// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui

import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.tabs.TabInfo
import com.intellij.ui.tabs.TabInfoIconHolder
import com.intellij.util.ui.EmptyIcon
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import javax.swing.JLabel

@TestApplication
internal class TabInfoTest {
  @Test
  fun `a new tab keeps the placeholder of its icon holder until an explicit clear`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val tab = TabInfo(JLabel())
    val placeholder = EmptyIcon.create(16)
    val holder = TabInfoIconHolder.default(tab)
    holder.setIcon(placeholder)

    tab.setIconHolder(holder)

    assertThat(tab.icon).isSameAs(placeholder)
    tab.setIcon(null)
    assertThat(tab.icon).isNull()
  }

  @Test
  fun `an existing tab transfers its icon to the new holder`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val icon = EmptyIcon.create(24)
    val tab = TabInfo(JLabel()).setIcon(icon)
    val holder = TabInfoIconHolder.default(tab)
    holder.setIcon(EmptyIcon.create(16))

    tab.setIconHolder(holder)

    assertThat(holder.getIcon()).isSameAs(icon)
  }
}
