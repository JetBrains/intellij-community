// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan.changeSignature;

import com.intellij.refactoring.RefactoringBundle;
import com.intellij.refactoring.modplan.ModPlanOption;
import org.jetbrains.annotations.NotNull;

/**
 * The change signature options that every language may read.
 */
public final class ModPlanChangeSignatureOptions {
  /**
   * The complete new parameter list of the method, one parameter on each line, in the text of {@link ModPlanSignatureChange#format}.
   * The engine parses it and gives the value to {@link ModPlanChangeSignatureProvider#analyze}. A text that cannot be parsed refuses
   * the run.
   */
  public static final @NotNull ModPlanOption<String> PARAMETERS =
    ModPlanOption.text("parameters", "", RefactoringBundle.messagePointer("modplan.change.signature.parameters"));

  /**
   * Whether the change of an overriding method changes its base method, and with it the whole hierarchy. It answers the question of
   * {@link ModPlanChangeSignatureProvider#prepareRequest}. False changes the requested method only, if the language permits it.
   */
  public static final @NotNull ModPlanOption<Boolean> CHANGE_BASE_METHOD =
    ModPlanOption.bool("changeBaseMethod", true, RefactoringBundle.messagePointer("modplan.change.signature.change.base.method"));

  private ModPlanChangeSignatureOptions() {
  }
}
