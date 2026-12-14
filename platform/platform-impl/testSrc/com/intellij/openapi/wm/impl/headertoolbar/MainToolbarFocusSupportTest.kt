// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl.headertoolbar

import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.openapi.actionSystem.impl.ActionToolbarImpl
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.testFramework.junit5.RunInEdt
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.ui.ClientProperty
import com.intellij.util.ref.GCWatcher
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.Dimension
import javax.swing.JPanel

/**
 * The focus support of the main toolbar ends the registrations of a component when the component leaves its container.
 * The container is the main toolbar or a header toolbar inside it.
 * The main toolbar lives as long as its frame, so a registration that outlives a component keeps that component and its actions.
 */
@TestApplication
@RunInEdt
internal class MainToolbarFocusSupportTest {
  @Test
  fun `a header toolbar that leaves the main toolbar keeps no registration of the focus support`(@TestDisposable disposable: Disposable) {
    val mainToolbar = JPanel()
    MainToolbarFocusSupport(toolbar = mainToolbar, parentDisposable = disposable).registerComponent(mainToolbar)

    addAndRemoveHeaderToolbar(mainToolbar).ensureCollected()
  }

  @Test
  fun `a button that a reset of its header toolbar removes keeps no registration of the focus support`(@TestDisposable disposable: Disposable) {
    val mainToolbar = JPanel()
    MainToolbarFocusSupport(toolbar = mainToolbar, parentDisposable = disposable).registerComponent(mainToolbar)
    val headerToolbar = ActionToolbarImpl(PLACE, DefaultActionGroup(), true)
    mainToolbar.add(headerToolbar)

    addButtonAndResetHeaderToolbar(headerToolbar).ensureCollected()
  }

  /** Adds a header toolbar with one button to [mainToolbar], removes the toolbar again, and answers a watcher of the toolbar. */
  private fun addAndRemoveHeaderToolbar(mainToolbar: JPanel): GCWatcher {
    val action = DumbAwareAction.create {}
    val headerToolbar = ActionManager.getInstance().createActionToolbar(PLACE, DefaultActionGroup(action), true).component
    val button = ActionButton(action, Presentation(), PLACE, Dimension(10, 10))
    headerToolbar.add(button)
    mainToolbar.add(headerToolbar)
    assertThat(ClientProperty.get(button, AnAction.ACTIONS_KEY).orEmpty()).hasSize(1)

    mainToolbar.remove(headerToolbar)
    assertThat(ClientProperty.get(button, AnAction.ACTIONS_KEY).orEmpty()).isEmpty()
    return GCWatcher.tracking(headerToolbar)
  }

  /**
   * Adds a button to [headerToolbar], resets the toolbar, and answers a watcher of the button.
   * A plugin unload resets each toolbar in the same way, and the header toolbar stays in the main toolbar.
   */
  private fun addButtonAndResetHeaderToolbar(headerToolbar: ActionToolbarImpl): GCWatcher {
    val action = DumbAwareAction.create {}
    val button = ActionButton(action, Presentation(), PLACE, Dimension(10, 10))
    headerToolbar.add(button)
    assertThat(ClientProperty.get(button, AnAction.ACTIONS_KEY).orEmpty()).hasSize(1)

    headerToolbar.reset()
    assertThat(ClientProperty.get(button, AnAction.ACTIONS_KEY).orEmpty()).isEmpty()
    return GCWatcher.tracking(button)
  }
}

private const val PLACE = "MainToolbarFocusSupportTest"
