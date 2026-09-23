// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.hint.popups

import androidx.compose.runtime.Composable
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import org.jetbrains.compose.swing.foundation.graphics.RectangleShape
import org.jetbrains.compose.swing.foundation.graphics.background
import org.jetbrains.compose.swing.foundation.layout.Box
import org.jetbrains.compose.swing.foundation.layout.ConstrainedScope
import org.jetbrains.compose.swing.foundation.layout.fillMaxWidth
import org.jetbrains.compose.swing.foundation.layout.height
import org.jetbrains.compose.swing.foundation.layout.widthIn
import org.jetbrains.compose.swing.modifier.SwingModifier

@Composable
internal fun ConstrainedScope.HorizontalSeparator(modifier: SwingModifier = SwingModifier) {
  Box(modifier.fillMaxWidth().widthIn(max = 0).height(JBUI.scale(1)).background(UIUtil.getTooltipSeparatorColor(), RectangleShape))
}
