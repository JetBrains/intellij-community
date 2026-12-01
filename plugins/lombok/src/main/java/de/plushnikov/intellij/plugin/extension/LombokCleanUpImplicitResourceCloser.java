// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.extension;

import com.intellij.codeInspection.resources.ImplicitResourceCloser;
import com.intellij.psi.PsiVariable;
import de.plushnikov.intellij.plugin.LombokClassNames;
import de.plushnikov.intellij.plugin.util.PsiAnnotationSearchUtil;
import org.jetbrains.annotations.NotNull;

/**
 * Implement additional way to close AutoCloseables by @lombok.Cleanup for IntelliJ
 */
public final class LombokCleanUpImplicitResourceCloser implements ImplicitResourceCloser {

  @Override
  public boolean isSafelyClosed(@NotNull PsiVariable variable) {
    return PsiAnnotationSearchUtil.isAnnotatedWith(variable, LombokClassNames.CLEANUP);
  }
}
