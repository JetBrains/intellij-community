// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.refactoring;

import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.refactoring.modplan.copy.impl.ModPlanCopyFlow;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link CopyTest} on the ModPlan engine, with the same test data. The copy fails if the flow gives it to the legacy copy.
 */
public class CopyOnModPlanTest extends CopyTest {
  @Override
  protected void copy(PsiElement[] elements, PsiDirectory targetDirectory) {
    assertTrue(ModPlanCopyFlow.INSTANCE.start(targetDirectory.getProject(), elements, targetDirectory, false));
    FileDocumentManager.getInstance().saveAllDocuments();
  }
}
