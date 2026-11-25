// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.keymap.KeymapManager
import com.intellij.openapi.util.Disposer
import org.assertj.core.api.Assertions.assertThat
import java.awt.AWTEvent
import java.awt.event.KeyEvent
import javax.swing.JLabel

fun dispatchOpenInRightSplitGesture(disposable: Disposable, action: () -> Unit) {
  val shortcut = KeymapManager.getInstance().activeKeymap.getShortcuts(IdeActions.ACTION_OPEN_IN_RIGHT_SPLIT)
    .filterIsInstance<KeyboardShortcut>().firstOrNull()
  assertThat(shortcut).describedAs("The active keymap must bind Open in Right Split").isNotNull()
  val keyStroke = shortcut!!.firstKeyStroke
  val gesture = KeyEvent(JLabel(), KeyEvent.KEY_PRESSED, System.currentTimeMillis(),
                         keyStroke.modifiers, keyStroke.keyCode, KeyEvent.CHAR_UNDEFINED)
  val dispatcherDisposable = Disposer.newDisposable(disposable, "open mode gesture")
  var dispatched = false
  try {
    IdeEventQueue.getInstance().addDispatcher(object : IdeEventQueue.NonLockedEventDispatcher {
      override fun dispatch(e: AWTEvent): Boolean {
        if (e !== gesture) return false
        dispatched = true
        action()
        return true
      }
    }, dispatcherDisposable)
    IdeEventQueue.getInstance().dispatchEvent(gesture)
    assertThat(dispatched).isTrue()
  }
  finally {
    Disposer.dispose(dispatcherDisposable)
  }
}
