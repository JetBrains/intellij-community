// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.problem;

import com.intellij.lombok.shared.LombokBundle;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.PropertyKey;

/**
 * @author Plushnikov Michail
 */
public interface ProblemSink {
  boolean deepValidation();

  boolean success();

  void markFailed();

  LombokProblem addWarningMessage(@NotNull @PropertyKey(resourceBundle = LombokBundle.PATH_TO_BUNDLE) String key, Object @NotNull ... params);

  LombokProblem addErrorMessage(@NotNull @PropertyKey(resourceBundle = LombokBundle.PATH_TO_BUNDLE) String key, Object @NotNull ... params);

}
