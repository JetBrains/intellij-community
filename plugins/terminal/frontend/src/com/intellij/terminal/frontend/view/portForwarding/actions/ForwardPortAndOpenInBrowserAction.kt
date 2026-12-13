// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.frontend.view.portForwarding.actions

import com.intellij.ide.BrowserUtil
import org.jetbrains.plugins.terminal.TerminalBundle

internal class ForwardPortAndOpenInBrowserAction :
  ForwardPortActionBase(TerminalBundle.messagePointer("action.Terminal.PortForwarding.ForwardPortAndOpenInBrowser.text")) {
  override fun onPortForwarded(localPort: Int) {
    BrowserUtil.browse("http://127.0.0.1:$localPort")
  }
}