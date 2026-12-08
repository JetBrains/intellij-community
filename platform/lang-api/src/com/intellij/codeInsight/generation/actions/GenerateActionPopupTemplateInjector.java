// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.generation.actions;

import com.intellij.modcommand.ModCommandAction;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.DataContext;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

/**
 * Generate action could provide an action to edit corresponding file template. It would appear then in the subMenu of the Generate... popup
 */
public interface GenerateActionPopupTemplateInjector {
  @Nullable
  AnAction createEditTemplateAction(DataContext dataContext);

  /**
   * @return the ModCommand action of this item, or null when it has none.
   * The Generate popup shows its preview. Under the registry key {@code java.generate.modcommand}, the item also performs it.
   */
  @ApiStatus.Experimental
  default @Nullable ModCommandAction getModCommandAction() {
    return null;
  }
}
