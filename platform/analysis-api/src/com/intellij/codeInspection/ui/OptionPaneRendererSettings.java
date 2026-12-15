// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection.ui;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

/**
 * The options of {@link OptionPaneRenderer#render(com.intellij.codeInspection.options.OptionController, java.util.function.Supplier,
 * com.intellij.openapi.Disposable, com.intellij.openapi.project.Project, OptionPaneRendererSettings)}.
 * Start from {@link #DEFAULT} and add each option with a {@code with...} method, for example
 * {@code OptionPaneRendererSettings.DEFAULT.withSelectAllButtons()}.
 */
@ApiStatus.Internal
public final class OptionPaneRendererSettings {
  public static final @NotNull OptionPaneRendererSettings DEFAULT = new OptionPaneRendererSettings(false);

  private final boolean mySelectAllButtons;

  private OptionPaneRendererSettings(boolean selectAllButtons) {
    mySelectAllButtons = selectAllButtons;
  }

  /**
   * Adds "Select all" and "Unselect all" under each list of checkboxes: two or more checkboxes and nothing else in one group or in the pane.
   * Use it in a dialog that asks the user once, such as the options of a fix or the questions of a refactoring.
   */
  public @NotNull OptionPaneRendererSettings withSelectAllButtons() {
    return new OptionPaneRendererSettings(true);
  }

  public boolean hasSelectAllButtons() {
    return mySelectAllButtons;
  }
}
