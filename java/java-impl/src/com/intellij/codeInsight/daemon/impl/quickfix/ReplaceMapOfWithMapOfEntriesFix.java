// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.daemon.impl.quickfix;

import com.intellij.codeInspection.CommonQuickFixBundle;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.modcommand.PsiUpdateModCommandAction;
import com.intellij.psi.PsiMethodCallExpression;
import com.siyeh.ig.psiutils.MapOfEntriesUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Replaces a {@code Map.of()} call that does not resolve because it has too many arguments with a {@code Map.ofEntries()} call.
 * Each key-value pair becomes a {@code Map.entry()} call.
 */
public final class ReplaceMapOfWithMapOfEntriesFix extends PsiUpdateModCommandAction<PsiMethodCallExpression> {
  private ReplaceMapOfWithMapOfEntriesFix(@NotNull PsiMethodCallExpression call) {
    super(call);
  }

  /**
   * Returns the fix for {@code call}, or {@code null} when {@code call} is not an unresolved {@code Map.of()} call with key-value pairs.
   */
  public static @Nullable ReplaceMapOfWithMapOfEntriesFix create(@NotNull PsiMethodCallExpression call) {
    return MapOfEntriesUtil.isUnresolvedMapOf(call) ? new ReplaceMapOfWithMapOfEntriesFix(call) : null;
  }

  @Override
  public @NotNull String getFamilyName() {
    return CommonQuickFixBundle.message("fix.replace.with.x", MapOfEntriesUtil.MAP_OF_ENTRIES_CALL_TEXT);
  }

  @Override
  protected void invoke(@NotNull ActionContext context, @NotNull PsiMethodCallExpression call, @NotNull ModPsiUpdater updater) {
    MapOfEntriesUtil.replaceWithMapOfEntries(call);
  }
}
