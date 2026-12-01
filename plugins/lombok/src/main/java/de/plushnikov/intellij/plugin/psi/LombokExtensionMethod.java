// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.psi;

import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiParameter;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class LombokExtensionMethod extends LombokDelegateMethod  {
  public LombokExtensionMethod(@NotNull PsiMethod staticMethod) {
    super(staticMethod);
  }

  @Override
  public @Nullable PsiParameter getTargetReceiverParameter() {
    return getTargetMethod().getParameterList().getParameter(0);
  }

  @Override
  public @Nullable PsiParameter getTargetParameter(int index) {
    return getTargetMethod().getParameterList().getParameter(index + 1);
  }
}
