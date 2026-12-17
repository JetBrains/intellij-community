// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl.status

import com.intellij.openapi.application.UI
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.CustomStatusBarWidget
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.BorderLayout
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.SwingUtilities

@TestApplication
internal class IdeStatusBarLeftWidgetTest {
  @Test
  fun `addWidgetToLeft mounts widget in WEST region, registers it, and removes and disposes it on parent dispose`(): Unit = timeoutRunBlocking {
    val scope = CoroutineScope(SupervisorJob())
    val parentDisposable = Disposer.newDisposable("left-widget-test")
    var disposed = false
    val label = JLabel("Left app widget")
    val widget = object : CustomStatusBarWidget {
      override fun ID(): String = "TestLeftCustomWidget"
      override fun getComponent(): JComponent = label
      override fun dispose() {
        disposed = true
      }
    }

    try {
      withContext(Dispatchers.UI) {
        val statusBar = IdeStatusBarImpl(parentCs = scope, getProject = { null }, addToolWindowWidget = false)
        statusBar.addWidgetToLeft(widget, parentDisposable)

        assertThat(statusBar.getWidget(widget.ID())).isSameAs(widget)
        val wrapper = statusBar.getWidgetComponent(widget.ID())
        assertThat(wrapper).isNotNull()
        val west = (statusBar.layout as BorderLayout).getLayoutComponent(BorderLayout.WEST) as? JPanel
        assertThat(west).isNotNull()
        assertThat(SwingUtilities.isDescendingFrom(label, west)).isTrue()
        assertThat(statusBar.getFocusableWidgetComponents()).contains(wrapper)
        assertThat(disposed).isFalse()

        Disposer.dispose(parentDisposable)
        UIUtil.dispatchAllInvocationEvents()

        assertThat(statusBar.getWidget(widget.ID())).isNull()
        assertThat(SwingUtilities.isDescendingFrom(label, west)).isFalse()
        assertThat(statusBar.getFocusableWidgetComponents()).doesNotContain(wrapper)
        assertThat(disposed).isTrue()
      }
    }
    finally {
      Disposer.dispose(parentDisposable)
      scope.cancel()
    }
  }
}
