// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.memberPullUp;

import com.intellij.codeInspection.util.IntentionName;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiMethod;
import com.intellij.refactoring.RefactoringActionHandler;
import com.intellij.refactoring.util.DocCommentPolicy;
import com.intellij.refactoring.util.classMembers.MemberInfo;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public interface JavaPullUpHandlerBase extends RefactoringActionHandler {
  void runSilently(@NotNull PsiClass sourceClass,
                   PsiClass targetSuperClass,
                   MemberInfo[] membersToMove,
                   DocCommentPolicy javaDocPolicy);

  /**
   * @return the action that pulls {@code method} up to {@code targetClass} and makes it abstract, with no dialog; null if this handler has
   * no such action, and the caller runs {@link #runSilently}
   */
  default @Nullable ModCommandAction createPullUpAction(@NotNull PsiMethod method,
                                                        @NotNull PsiClass targetClass,
                                                        @NotNull @IntentionName String text) {
    return null;
  }
}
