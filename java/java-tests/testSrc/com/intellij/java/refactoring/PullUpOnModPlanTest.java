// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.refactoring;

import com.intellij.psi.PsiClass;
import com.intellij.refactoring.util.classMembers.MemberInfo;
import com.intellij.testFramework.junit5.TestApplication;
import org.junit.jupiter.api.extension.ExtendWith;
/**
 * {@link PullUpTest} on the ModPlan engine, with the same test data: the twin pulls the members up with the plan of the engine. A test
 * of {@link PullUpKnownGapsExtension} must fail with the failure of its gap.
 */
@TestApplication
@ExtendWith(PullUpKnownGapsExtension.class)
public class PullUpOnModPlanTest extends PullUpTest {
  @Override
  protected void pullUp(PsiClass sourceClass, PsiClass targetClass, MemberInfo[] infos) {
    PullUpModPlanTestSupport.pullUp(sourceClass, targetClass, infos);
  }
}
