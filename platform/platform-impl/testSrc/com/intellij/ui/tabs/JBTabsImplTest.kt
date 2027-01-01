// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.tabs

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.ui.tabs.impl.JBTabsImpl
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.BorderLayout
import javax.swing.JPanel
import javax.swing.JRootPane

@TestApplication
internal class JBTabsImplTest {
  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  fun `adding hidden tabs when empty does not select, attach, or notify them`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val tabs = object : JBTabsImpl(null, disposable) {
        override fun isDisplayable(): Boolean = true
      }
      val selectionEvents = mutableListOf<Pair<TabInfo?, TabInfo?>>()
      tabs.addListener(object : TabsListener {
        override fun selectionChanged(oldSelection: TabInfo?, newSelection: TabInfo?) {
          selectionEvents.add(oldSelection to newSelection)
        }
      }, disposable)

      val firstHiddenComponent = TrackingPanel()
      val secondHiddenComponent = TrackingPanel()
      val firstHidden = TabInfo(firstHiddenComponent).setText("Hidden 1").apply { isHidden = true }
      val secondHidden = TabInfo(secondHiddenComponent).setText("Hidden 2").apply { isHidden = true }

      tabs.addTab(firstHidden)
      tabs.addTab(secondHidden)

      assertThat(tabs.selectedInfo).isNull()
      assertThat(tabs.tabCount).isEqualTo(2)
      assertThat(firstHiddenComponent.parent).isNull()
      assertThat(secondHiddenComponent.parent).isNull()
      assertThat(firstHiddenComponent.addNotifyCount).isZero()
      assertThat(secondHiddenComponent.addNotifyCount).isZero()
      assertThat(selectionEvents).isEmpty()

      val visibleComponent = TrackingPanel()
      val visibleTab = TabInfo(visibleComponent).setText("Visible")
      tabs.addTab(visibleTab)

      assertThat(tabs.selectedInfo).isSameAs(visibleTab)
      assertThat(visibleComponent.parent).isSameAs(tabs)
      assertThat(firstHiddenComponent.parent).isNull()
      assertThat(secondHiddenComponent.parent).isNull()
      assertThat(firstHiddenComponent.addNotifyCount).isZero()
      assertThat(secondHiddenComponent.addNotifyCount).isZero()
      assertThat(selectionEvents).containsExactly(null to visibleTab)
    }

  @Test
  fun `adding a hidden tab while another tab is selected keeps selection and does not attach it`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val tabs = JBTabsImpl(null, disposable)
      val visibleComponent = JPanel()
      val visibleTab = tabs.addTab(TabInfo(visibleComponent).setText("Visible"))
      val hiddenComponent = TrackingPanel()
      val hiddenTab = TabInfo(hiddenComponent).setText("Hidden").apply { isHidden = true }

      tabs.addTab(hiddenTab, 0)

      assertThat(tabs.selectedInfo).isSameAs(visibleTab)
      assertThat(visibleComponent.parent).isSameAs(tabs)
      assertThat(hiddenComponent.parent).isNull()
      assertThat(hiddenComponent.addNotifyCount).isZero()
    }

  @Test
  fun `hiding the selected tab detaches its component`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val tabs = JBTabsImpl(null, disposable)
      val firstComponent = JPanel()
      val secondComponent = JPanel()
      val first = tabs.addTab(TabInfo(firstComponent).setText("First"))
      val second = tabs.addTab(TabInfo(secondComponent).setText("Second"))

      assertThat(tabs.selectedInfo).isSameAs(first)
      assertThat(firstComponent.parent).isSameAs(tabs)

      first.isHidden = true

      assertThat(tabs.selectedInfo).isSameAs(second)
      assertThat(secondComponent.parent).isSameAs(tabs)
      assertThat(firstComponent.parent).isNull()
    }

  @Test
  fun `hiding the only visible tab detaches its component and clears selection`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val tabs = JBTabsImpl(null, disposable)
      val component = JPanel()
      val only = tabs.addTab(TabInfo(component).setText("Only"))

      assertThat(component.parent).isSameAs(tabs)

      only.isHidden = true

      assertThat(tabs.selectedInfo).isNull()
      assertThat(component.parent).isNull()
    }

  @Test
  fun `unhiding a previously hidden tab reattaches its component when selected`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val tabs = JBTabsImpl(null, disposable)
      val hiddenComponent = JPanel()
      val visibleComponent = JPanel()
      val hidden = tabs.addTab(TabInfo(hiddenComponent).setText("Hidden").apply { isHidden = true })
      val visible = tabs.addTab(TabInfo(visibleComponent).setText("Visible"))

      assertThat(hiddenComponent.parent).isNull()

      hidden.isHidden = false
      tabs.select(hidden, false)

      assertThat(tabs.selectedInfo).isSameAs(hidden)
      assertThat(hiddenComponent.parent).isSameAs(tabs)
      assertThat(visibleComponent.parent).isNull()
    }

  @Test
  fun `hiding a selected tab inside a root pane detaches its component once deferred removal runs`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val rootPane = JRootPane()
      val tabs = JBTabsImpl(null, disposable)
      rootPane.contentPane.add(tabs, BorderLayout.CENTER)
      val firstComponent = JPanel()
      val secondComponent = JPanel()
      val first = tabs.addTab(TabInfo(firstComponent).setText("First"))
      val second = tabs.addTab(TabInfo(secondComponent).setText("Second"))

      assertThat(firstComponent.rootPane).isSameAs(rootPane)

      first.isHidden = true
      UIUtil.dispatchAllInvocationEvents()

      assertThat(tabs.selectedInfo).isSameAs(second)
      assertThat(secondComponent.parent).isSameAs(tabs)
      assertThat(firstComponent.parent).isNull()
    }

  @Test
  fun `hiding a tab does not disturb a component reparented elsewhere`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val tabs = JBTabsImpl(null, disposable)
      val firstComponent = JPanel()
      val first = tabs.addTab(TabInfo(firstComponent).setText("First"))
      val otherParent = JPanel()
      otherParent.add(firstComponent)

      first.isHidden = true

      assertThat(firstComponent.parent).isSameAs(otherParent)
    }

  private class TrackingPanel : JPanel() {
    var addNotifyCount: Int = 0
      private set

    override fun addNotify() {
      addNotifyCount++
      super.addNotify()
    }
  }
}
