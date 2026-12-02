// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections.quickfix;

import com.intellij.codeInsight.intention.PriorityAction;
import com.intellij.codeInspection.util.IntentionFamilyName;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.modcommand.ModLaunchEditorAction;
import com.intellij.modcommand.Presentation;
import com.jetbrains.python.PyBundle;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;

/**
 * Runs the editor action "Fill Paragraph" at the caret.
 */
@ApiStatus.Internal
public final class PyFillParagraphFix implements ModCommandAction {
  private static final @NonNls String FILL_PARAGRAPH_ACTION_ID = "FillParagraph";

  @Override
  public @IntentionFamilyName @NotNull String getFamilyName() {
    return PyBundle.message("QFIX.fill.paragraph");
  }

  @Override
  public @NotNull Presentation getPresentation(@NotNull ActionContext context) {
    return Presentation.of(getFamilyName()).withPriority(PriorityAction.Priority.HIGH);
  }

  @Override
  public @NotNull ModCommand perform(@NotNull ActionContext context) {
    return new ModLaunchEditorAction(FILL_PARAGRAPH_ACTION_ID, false);
  }

  @Override
  public boolean availableInBatchMode() {
    return false;
  }
}
