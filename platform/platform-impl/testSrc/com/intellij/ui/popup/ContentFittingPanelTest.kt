// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.popup

import com.intellij.openapi.application.EDT
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.BorderLayout
import java.awt.Dimension
import javax.swing.JPanel

@TestApplication
internal class ContentFittingPanelTest {
  @Test
  fun `a showing panel fits to each new preferred size of its content`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = JPanel().apply { preferredSize = Dimension(100, 50) }
    val panel = ShowingPanel(content)
    val fits = ArrayList<Dimension>()
    panel.contentFitter = Runnable { fits += panel.preferredSize }

    panel.validate()
    assertThat(fits).containsExactly(Dimension(100, 50))

    content.preferredSize = Dimension(200, 80)
    content.invalidate()
    panel.validate()
    assertThat(fits).containsExactly(Dimension(100, 50), Dimension(200, 80))
  }

  @Test
  fun `a preferred size that the popup sets on the panel does not hide a change of its content`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val content = JPanel().apply { preferredSize = Dimension(100, 50) }
      val panel = ShowingPanel(content)
      val fits = ArrayList<Dimension>()
      panel.contentFitter = Runnable { fits += content.preferredSize }
      panel.validate()

      panel.preferredSize = Dimension(100, 50)
      content.preferredSize = Dimension(300, 120)
      content.invalidate()
      panel.validate()

      assertThat(fits).containsExactly(Dimension(100, 50), Dimension(300, 120))
    }

  @Test
  fun `a layout change that keeps the preferred size fits nothing`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = JPanel().apply { preferredSize = Dimension(100, 50) }
    val panel = ShowingPanel(content)
    var fits = 0
    panel.contentFitter = Runnable { fits++ }
    panel.validate()

    content.invalidate()
    panel.validate()

    assertThat(fits).isEqualTo(1)
  }

  @Test
  fun `only a panel with a fitter is a validate root`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val panel = ShowingPanel(JPanel())
    assertThat(panel.isValidateRoot).isFalse()

    panel.contentFitter = Runnable {}
    assertThat(panel.isValidateRoot).isTrue()

    panel.contentFitter = null
    assertThat(panel.isValidateRoot).isFalse()
  }

  @Test
  fun `a popup with a fitter follows its content`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val popup = JBPopupFactory.getInstance().createComponentPopupBuilder(JPanel(), null).createPopup() as AbstractPopup
    try {
      assertThat(popup.content.isValidateRoot).isFalse()

      popup.setContentFitter {}

      assertThat(popup.content.isValidateRoot).isTrue()
    }
    finally {
      Disposer.dispose(popup)
    }
  }

  private class ShowingPanel(content: JPanel) : ContentFittingPanel(BorderLayout()) {
    init {
      add(content, BorderLayout.CENTER)
    }

    override fun isShowing(): Boolean = true
  }
}
