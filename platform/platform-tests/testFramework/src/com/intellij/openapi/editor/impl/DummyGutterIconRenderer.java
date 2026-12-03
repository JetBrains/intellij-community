// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl;

import com.intellij.openapi.editor.markup.GutterIconRenderer;
import com.intellij.util.ui.EmptyIcon;
import org.jetbrains.annotations.NotNull;

import javax.swing.Icon;

public final class DummyGutterIconRenderer extends GutterIconRenderer {
  public static final GutterIconRenderer INSTANCE = new DummyGutterIconRenderer();

  private DummyGutterIconRenderer() {
  }

  @Override
  public boolean equals(Object obj) {
    return this == obj;
  }

  @Override
  public int hashCode() {
    return 0;
  }

  @Override
  public @NotNull Icon getIcon() {
    return EmptyIcon.ICON_0;
  }
}
