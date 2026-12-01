// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.psi;

import com.intellij.lang.Language;
import com.intellij.psi.PsiAnnotationMemberValue;
import com.intellij.psi.PsiArrayInitializerMemberValue;
import com.intellij.psi.PsiManager;
import com.intellij.psi.SyntheticElement;
import com.intellij.psi.impl.light.LightElement;
import org.jetbrains.annotations.NotNull;

public class LombokLightArrayInitializerMemberValue extends LightElement implements PsiArrayInitializerMemberValue, SyntheticElement {

  public LombokLightArrayInitializerMemberValue(@NotNull PsiManager manager,
                                                @NotNull Language language) {
    super(manager, language);
  }

  @Override
  public String toString() {
    return "LombokLightArrayInitializerMemberValue:" + getName();
  }

  @Override
  public PsiAnnotationMemberValue @NotNull [] getInitializers() {
    return PsiAnnotationMemberValue.EMPTY_ARRAY;
  }
}
