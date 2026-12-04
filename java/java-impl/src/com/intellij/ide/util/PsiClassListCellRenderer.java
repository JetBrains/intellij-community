// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.util;

import com.intellij.psi.PsiClass;

/**
 * @deprecated It extends the obsolete {@link PsiElementListCellRenderer}, which reads PSI on the EDT.
 * Use {@link com.intellij.codeInsight.navigation.PsiTargetNavigator} instead.
 */
@Deprecated(forRemoval = true)
public class PsiClassListCellRenderer extends DelegatingPsiElementCellRenderer<PsiClass> {

  public PsiClassListCellRenderer() {
    super(PsiClassRenderingInfo.INSTANCE);
  }

  // For binary compatibility
  @Override
  public String getElementText(PsiClass element) {
    return super.getElementText(element);
  }

  // For binary compatibility
  @Override
  protected String getContainerText(PsiClass element, String name) {
    return super.getContainerText(element, name);
  }
}
