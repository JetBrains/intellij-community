// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.properties.editor;

import com.intellij.codeInspection.options.OptDropdown;
import com.intellij.lang.properties.IProperty;
import com.intellij.lang.properties.PropertiesBundle;
import com.intellij.lang.properties.psi.PropertiesFile;
import com.intellij.model.SymbolPointer;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.refactoring.modplan.ModPlan;
import com.intellij.refactoring.modplan.ModPlanExecutionResult;
import com.intellij.refactoring.modplan.ModPlanExecutor;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanQuestion;
import com.intellij.refactoring.modplan.ModPlanRequest;
import com.intellij.refactoring.modplan.copy.ModPlanCopyOptions;
import com.intellij.testFramework.ModPlanTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.containers.ContainerUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * The copy of a property on the ModPlan engine, see {@link ModPlanPropertyCopyRefactoring}. The legacy copy, {@link PropertiesCopyHandler},
 * has no test: it asks a Yes/No question when a locale has no file in the target bundle.
 */
public class ModPlanPropertyCopyTest extends BasePlatformTestCase {
  public void testCopiesTheKeyIntoTheFileOfEachLocaleOfTheTargetBundle() {
    PsiFile defaultFile = myFixture.addFileToProject("a.properties", "key=v\n");
    PsiFile germanFile = myFixture.addFileToProject("a_de.properties", "key=w\n");
    PsiFile targetDefaultFile = myFixture.addFileToProject("b.properties", "other=1\n");
    PsiFile targetGermanFile = myFixture.addFileToProject("b_de.properties", "other=2\n");

    ModPlan plan = plan(keyOf(defaultFile, "key"), optionsTo("key2", targetDefaultFile));

    execute(plan);
    assertEquals("key2=v\nother=1\n", targetDefaultFile.getText());
    assertEquals("key2=w\nother=2\n", targetGermanFile.getText());
    assertEquals("key=v\n", defaultFile.getText());
    assertEquals("key=w\n", germanFile.getText());
  }

  /** The legacy copy asks whether to go on; the engine copies the other locales after the user confirms the conflict. */
  public void testLocaleWithoutAFileInTheTargetBundleIsAConflict() {
    PsiFile defaultFile = myFixture.addFileToProject("a.properties", "key=v\n");
    myFixture.addFileToProject("a_de.properties", "key=w\n");
    PsiFile targetDefaultFile = myFixture.addFileToProject("b.properties", "other=1\n");

    ModPlan plan = plan(keyOf(defaultFile, "key"), optionsTo("key2", targetDefaultFile));

    assertTrue(plan instanceof ModPlan.AcceptedPlan accepted && accepted.getConflicts().needsConfirmation());
    execute(plan);
    assertEquals("key2=v\nother=1\n", targetDefaultFile.getText());
  }

  /** The legacy dialog does not accept a key that the target bundle has. */
  public void testKeyOfTheTargetBundleRefusesTheCopy() {
    PsiFile defaultFile = myFixture.addFileToProject("a.properties", "key=v\n");
    PsiFile targetDefaultFile = myFixture.addFileToProject("b.properties", "key2=1\n");

    ModPlan plan = plan(keyOf(defaultFile, "key"), optionsTo("key2", targetDefaultFile));

    assertEquals(PropertiesBundle.message("copy.property.with.name.0.already.exists.conflict", "key2"),
                 ((ModPlan.RefusedPlan)plan).getMessage());
  }

  /** The legacy dialog does not accept an empty name. */
  public void testEmptyNameRefusesTheCopy() {
    PsiFile defaultFile = myFixture.addFileToProject("a.properties", "key=v\n");
    PsiFile targetDefaultFile = myFixture.addFileToProject("b.properties", "other=1\n");

    ModPlan plan = plan(keyOf(defaultFile, "key"), optionsTo("", targetDefaultFile));

    assertEquals(PropertiesBundle.message("copy.property.name.must.be.not.empty.error"), ((ModPlan.RefusedPlan)plan).getMessage());
  }

  public void testPropertiesOfTwoKeysAreNotSupported() {
    PsiFile defaultFile = myFixture.addFileToProject("a.properties", "first=1\nsecond=2\n");

    ModPlanRequest request = new ModPlanRequest(getProject(), List.of(SymbolPointer.of(keyOf(defaultFile, "first")),
                                                                      SymbolPointer.of(keyOf(defaultFile, "second"))),
                                                ModPlanOptionValues.EMPTY);

    assertFalse(ReadAction.computeBlocking(() -> ModPlanPropertyCopyRefactoring.INSTANCE.isSupported(request)));
  }

  /** As the legacy dialog, the form of a client without it starts with the key and the bundle of the property, and lists the bundles. */
  public void testFallbackFormStartsWithTheKeyAndTheBundleOfTheProperty() {
    PsiFile defaultFile = myFixture.addFileToProject("a.properties", "key=v\n");
    PsiFile targetDefaultFile = myFixture.addFileToProject("b.properties", "other=1\n");
    ModPlanRequest request = new ModPlanRequest(getProject(), List.of(SymbolPointer.of(keyOf(defaultFile, "key"))), ModPlanOptionValues.EMPTY);
    List<ModPlanQuestion> questions = new ArrayList<>();

    inBackground(() -> ModPlanTestUtil.runAnswering(request, ModPlanPropertyCopyRefactoring.INSTANCE::chain, (question, values) -> {
      questions.add(question);
      return values.with(ModPlanCopyOptions.NEW_NAME, "key2")
        .with(ModPlanPropertyCopyRefactoring.TARGET_BUNDLE, targetDefaultFile.getVirtualFile().getUrl());
    }));

    ModPlanQuestion.Form form = ((ModPlanQuestion.Custom)assertOneElement(questions)).fallback();
    assertNotNull(form);
    ModPlanOptionValues startValues = inBackground(() -> form.storage().load(ModPlanOptionValues.EMPTY));
    assertEquals("key", startValues.get(ModPlanCopyOptions.NEW_NAME));
    assertEquals(defaultFile.getVirtualFile().getUrl(), startValues.get(ModPlanPropertyCopyRefactoring.TARGET_BUNDLE));
    OptDropdown bundles = (OptDropdown)form.pane().findControls(ModPlanPropertyCopyRefactoring.TARGET_BUNDLE.getId()).getFirst();
    assertEquals(List.of(defaultFile.getVirtualFile().getUrl(), targetDefaultFile.getVirtualFile().getUrl()),
                 ContainerUtil.map(bundles.options(), OptDropdown.Option::key));
  }

  private static PsiElement keyOf(PsiFile file, String key) {
    IProperty property = ((PropertiesFile)file).findPropertyByKey(key);
    assertNotNull(key, property);
    return property.getPsiElement();
  }

  private static ModPlanOptionValues optionsTo(String newName, PsiFile targetBundleFile) {
    return ModPlanOptionValues.EMPTY.with(ModPlanCopyOptions.NEW_NAME, newName)
      .with(ModPlanPropertyCopyRefactoring.TARGET_BUNDLE, targetBundleFile.getVirtualFile().getUrl());
  }

  private ModPlan plan(PsiElement property, ModPlanOptionValues optionValues) {
    ModPlanRequest request = new ModPlanRequest(getProject(), List.of(SymbolPointer.of(property)), optionValues);
    return inBackground(() -> {
      assertTrue(ModPlanPropertyCopyRefactoring.INSTANCE.isSupported(request));
      return ModPlanPropertyCopyRefactoring.INSTANCE.plan(request);
    });
  }

  private static void execute(ModPlan plan) {
    assertTrue(plan.toString(), plan instanceof ModPlan.AcceptedPlan);
    assertEquals(ModPlanExecutionResult.Applied.INSTANCE, ModPlanExecutor.execute(((ModPlan.AcceptedPlan)plan).getExecution(), true));
  }

  private static <T> T inBackground(ThrowableComputable<T, RuntimeException> action) {
    try {
      return ApplicationManager.getApplication().executeOnPooledThread(
        () -> ProgressManager.getInstance().runProcess(() -> ReadAction.computeBlocking(action), new EmptyProgressIndicator())).get();
    }
    catch (Exception e) {
      throw new RuntimeException(e);
    }
  }
}
