// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.junit;

import com.intellij.psi.PsiMethod;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

/**
 * A recognizer of a test method that a test engine finds by its own rules, such as a Spock feature method.
 */
@ApiStatus.Internal
public interface ExternalTestMethodRecognizer {
  /** @return whether the test engine of the class of {@code method} runs {@code method} as a test */
  boolean isTestMethod(@NotNull PsiMethod method);
}