// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection.equalsAndHashcode;

import com.intellij.codeInsight.generation.GenerateEqualsHashCodeModCommandAction;
import com.intellij.codeInspection.LocalQuickFix;

/**
 * @author Bas Leijdekkers
 */
public final class EqualsAndHashcode extends EqualsAndHashcodeBase {

  @Override
  protected LocalQuickFix[] buildFixes(boolean isOnTheFly, boolean hasEquals) {
    if (!isOnTheFly) {
      return LocalQuickFix.EMPTY_ARRAY;
    }
    return new LocalQuickFix[]{LocalQuickFix.from(new GenerateEqualsHashCodeModCommandAction())};
  }
}
