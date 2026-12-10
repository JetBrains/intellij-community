// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.groovy.spock;

import com.intellij.execution.junit.ExternalTestMethodRecognizer;
import com.intellij.psi.PsiMethod;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.plugins.groovy.ext.spock.SpockUtils;

final class SpockTestMethodRecognizer implements ExternalTestMethodRecognizer {
  @Override
  public boolean isTestMethod(@NotNull PsiMethod method) {
    return SpockUtils.isTestMethod(method);
  }
}