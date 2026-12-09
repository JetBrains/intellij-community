// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.refactoring;

import com.intellij.psi.PsiClass;
import com.intellij.refactoring.util.classMembers.MemberInfo;
import com.intellij.testFramework.junit5.TestApplication;

/** {@link PullUpMultifileTest} on the ModPlan engine, with the same test data. */
@TestApplication
public class PullUpMultifileOnModPlanTest extends PullUpMultifileTest {
  @Override
  protected void pullUp(PsiClass srcClass, PsiClass targetClass, MemberInfo[] membersToMove) {
    PullUpModPlanTestSupport.pullUp(srcClass, targetClass, membersToMove);
  }
}
