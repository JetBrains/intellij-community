// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.compose.swing.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.intellij.codeInsight.hint.HintManagerImpl
import com.intellij.ide.IdeBundle
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ex.AnActionListener
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.compose.swing.test.SwingMatcher
import org.jetbrains.compose.swing.test.interaction.performClick
import org.jetbrains.compose.swing.test.onAllNodesOfType
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Test
import javax.swing.JLabel
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@TestApplication
class PageSwitcherTest {

  @Test
  fun switchesPagesAndWrapsAround() = runComposeSwingTest {
    var pageIndex by mutableIntStateOf(0)

    setContent {
      PageSwitcher(
        pageIndex = pageIndex,
        pageCount = 3,
        onPageChange = { pageIndex = it },
      )
    }

    val label = onNodeOfType<JLabel>().fetch()
    val buttons = onAllNodesOfType<ActionButton>()
    buttons.assertCountEquals(2)
    val previous = buttons.filterToOne(SwingMatcher.hasAccessibleName(IdeBundle.message("button.previous")))
    val next = buttons.filterToOne(SwingMatcher.hasAccessibleName(IdeBundle.message("button.next")))
    assertTrue(previous.fetch().x < label.x)
    assertTrue(label.x < next.fetch().x)
    assertEquals("1/3", label.text)

    previous.performClick()
    awaitIdle()
    assertEquals(2, pageIndex)
    assertEquals("3/3", label.text)

    next.performClick()
    awaitIdle()
    assertEquals(0, pageIndex)
    assertEquals("1/3", label.text)

    next.performClick()
    awaitIdle()
    assertEquals(1, pageIndex)
    assertEquals("2/3", label.text)
  }

  @Test
  fun clickKeepsAnOpenHintOpen() = runComposeSwingTest {
    val keepsHints = ArrayList<Boolean>()
    val disposable = Disposer.newDisposable()
    ApplicationManager.getApplication().messageBus.connect(disposable).subscribe(AnActionListener.TOPIC, object : AnActionListener {
      override fun beforeActionPerformed(action: AnAction, event: AnActionEvent) {
        keepsHints += HintManagerImpl.isActionToIgnore(action)
      }
    })

    try {
      setContent {
        PageSwitcher(pageIndex = 0, pageCount = 2, onPageChange = {})
      }

      val buttons = onAllNodesOfType<ActionButton>()
      buttons.filterToOne(SwingMatcher.hasAccessibleName(IdeBundle.message("button.previous"))).performClick()
      buttons.filterToOne(SwingMatcher.hasAccessibleName(IdeBundle.message("button.next"))).performClick()
    }
    finally {
      Disposer.dispose(disposable)
    }

    assertEquals(listOf(true, true), keepsHints)
  }
}
