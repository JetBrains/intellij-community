// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.properties;

import com.intellij.lang.properties.psi.PropertiesFile;
import com.intellij.model.SymbolPointer;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanRequest;
import com.intellij.refactoring.modplan.safeDelete.ModPlanSafeDeleteRefactoring;
import com.intellij.refactoring.modplan.safeDelete.impl.ModPlanSafeDeleteFlow;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.RegistryKey;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The safe delete of a property key on the ModPlan engine, through the bridge of the legacy delegates.
 */
@TestApplication
@RegistryKey(key = "refactoring.safeDelete.modPlan", value = "true")
public class PropertyKeysSafeDeleteOnModPlanTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @Test
  public void testKeyIsSupported() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile file = myFixture.addFileToProject("Messages.properties", "first=1\nsecond=2\n");
    myFixture.configureFromExistingVirtualFile(file.getVirtualFile());
    PsiElement key = keyOf(file, "first");

    assertTrue(ReadAction.computeBlocking(
      () -> ModPlanSafeDeleteRefactoring.getInstance().isSupported(new ModPlanRequest(myFixture.getProject(), List.of(SymbolPointer.of(key)), ModPlanOptionValues.EMPTY))));
  }

  /** As in the legacy flow, the key goes from every file of the bundle without a question. */
  @Test
  public void testKeyIsDeletedInEveryFileOfTheBundle() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile defaultFile = myFixture.addFileToProject("Messages.properties", "first=1\nsecond=2\n");
    myFixture.configureFromExistingVirtualFile(defaultFile.getVirtualFile());
    PsiFile germanFile = myFixture.addFileToProject("Messages_de.properties", "first=eins\nsecond=zwei\n");

    assertTrue(deleteOnModPlan(keyOf(defaultFile, "first")));

    String defaultText = ReadAction.computeBlocking(() -> defaultFile.getText());
    String germanText = ReadAction.computeBlocking(() -> germanFile.getText());
    assertFalse(defaultText.contains("first"), defaultText);
    assertTrue(defaultText.contains("second=2"), defaultText);
    assertFalse(germanText.contains("first"), germanText);
    assertTrue(germanText.contains("second=zwei"), germanText);
  }

  private static PsiElement keyOf(PsiFile file, String key) {
    IProperty property = ReadAction.computeBlocking(() -> ((PropertiesFile)file).findPropertyByKey(key));
    assertNotNull(property, key);
    return ReadAction.computeBlocking(() -> property.getPsiElement());
  }

  /** @return whether the flow on the ModPlan engine handled the deletion, which is false if the legacy flow had to run */
  private boolean deleteOnModPlan(PsiElement element) {
    Project project = codeInsightFixture.get().getProject();
    return EdtTestUtil.runInEdtAndGet(() -> ModPlanSafeDeleteFlow.INSTANCE.start(project, new PsiElement[]{element}, false, true, null, null));
  }
}
