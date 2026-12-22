// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.siyeh.ipp.collections;

import com.intellij.codeInspection.CommonQuickFixBundle;
import com.intellij.codeInspection.util.IntentionName;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiMethodCallExpression;
import com.siyeh.IntentionPowerPackBundle;
import com.siyeh.ig.psiutils.MapOfEntriesUtil;
import com.siyeh.ipp.base.MCIntention;
import com.siyeh.ipp.base.PsiElementPredicate;
import org.jetbrains.annotations.NotNull;

/**
 * Replaces a {@code Map.of(k1, v1, k2, v2)} call with {@code Map.ofEntries(Map.entry(k1, v1), Map.entry(k2, v2))}.
 * A {@code Map.of()} call that does not resolve because it has too many arguments gets
 * {@link com.intellij.codeInsight.daemon.impl.quickfix.ReplaceMapOfWithMapOfEntriesFix} instead.
 */
public final class ReplaceMapOfWithMapOfEntriesIntention extends MCIntention {
  @Override
  public @NotNull String getFamilyName() {
    return IntentionPowerPackBundle.message("replace.map.of.with.map.of.entries.intention.family.name");
  }

  @Override
  protected @IntentionName @NotNull String getTextForElement(@NotNull PsiElement element) {
    return CommonQuickFixBundle.message("fix.replace.with.x", MapOfEntriesUtil.MAP_OF_ENTRIES_CALL_TEXT);
  }

  @Override
  protected @NotNull PsiElementPredicate getElementPredicate() {
    return element -> element instanceof PsiMethodCallExpression call && MapOfEntriesUtil.canReplaceWithMapOfEntries(call);
  }

  @Override
  protected void invoke(@NotNull PsiElement element) {
    MapOfEntriesUtil.replaceWithMapOfEntries((PsiMethodCallExpression)element);
  }
}
