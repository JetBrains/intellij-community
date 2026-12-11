// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.propertyBased;

import com.intellij.lang.java.JavaLanguage;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.projectRoots.impl.JavaAwareProjectJdkTableImpl;
import com.intellij.openapi.util.RecursionManager;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.psi.PsiCodeBlock;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiInstanceOfExpression;
import com.intellij.psi.PsiLocalVariable;
import com.intellij.psi.PsiSwitchBlock;
import com.intellij.psi.PsiTypeCastExpression;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.SkipSlowTestLocally;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.testFramework.propertyBased.IntentionPolicy;
import com.intellij.testFramework.propertyBased.InvokeIntention;
import com.intellij.testFramework.propertyBased.MadTestingAction;
import com.intellij.testFramework.propertyBased.MadTestingUtil;
import com.intellij.testFramework.propertyBased.StripTestDataMarkup;
import com.siyeh.ig.psiutils.InstanceOfUtils;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.jetCheck.Generator;
import org.jetbrains.jetCheck.PropertyChecker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static com.intellij.testFramework.propertyBased.MadTestingUtil.withWriteIntent;

@SkipSlowTestLocally
@TestApplication
public class JavaFeatureSpecificSanityTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(LightJavaCodeInsightFixtureTestCase.JAVA_21);
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);

  @AfterEach
  void tearDown() {
    JavaAwareProjectJdkTableImpl.removeInternalJdkInTests();
  }

  @Test
  public void testSwitchExpressionSpecific() {
    checkScenarios(file -> getSwitchGenerator(file), Pattern.compile(" switch"));
  }

  @Test
  public void testPatternInstanceOfSpecific() {
    checkScenarios(file -> getPatternInstanceOfGenerator(file), Pattern.compile(" instanceof"));
  }

  @Test
  public void testPatternIfCanBeSwitchSpecific() {
    checkScenarios(file -> getIfCanBeSwitchGenerator(file), Pattern.compile(" if \\(\\w+ instanceof .+") );
  }

  private void checkScenarios(@NotNull Function<PsiFile, Generator<? extends MadTestingAction>> fileActions,
                              @NotNull Pattern pattern) {
    enableInspections();

    EdtTestUtil.runInEdtAndWait(() -> {
      PropertyChecker
        .customized().withIterationCount(30)
        .checkScenarios(createChooser(fileActions, pattern));
    }, false);
  }

  private void enableInspections() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    MadTestingUtil.enableAllInspections(myFixture.getProject(), JavaLanguage.INSTANCE, "GrazieInspection", "GrazieStyle");
    RecursionManager.disableMissedCacheAssertions(myFixture.getTestRootDisposable()); // https://youtrack.jetbrains.com/issue/IDEA-228814
  }

  @Contract(pure = true)
  private @NotNull Supplier<MadTestingAction> createChooser(@NotNull Function<PsiFile, Generator<? extends MadTestingAction>> fileActions,
                                                            @NotNull Pattern pattern) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    return MadTestingUtil.actionsOnFileContents(myFixture, PathManager.getHomePath(), f -> {
      try {
        return f.getName().endsWith(".java") && pattern.matcher(FileUtil.loadFile(f)).find();
      }
      catch (IOException e) {
        return false;
      }
    }, fileActions);
  }

  @Contract(pure = true)
  private static @NotNull Generator<MadTestingAction> getSwitchGenerator(@NotNull PsiFile file) {
    InvokeIntention anyIntentionInSwitchRange = new InvokeIntentionAtElement(
      file, new JavaIntentionPolicy(), PsiSwitchBlock.class, Function.identity());

    InvokeIntention replaceToEnhancedSwitchIntention = new InvokeIntentionAtElement(file, new IntentionPolicy() {
      @Override
      protected boolean shouldSkipIntention(@NotNull String actionText) {
        return !"Replace with 'switch' expression".equals(actionText) && !"Replace with enhanced 'switch' statement".equals(actionText);
      }
    }, PsiSwitchBlock.class, block -> block.getFirstChild());

    return Generator.sampledFrom(anyIntentionInSwitchRange, replaceToEnhancedSwitchIntention, withWriteIntent(new StripTestDataMarkup(file)));
  }

  @Contract(pure = true)
  private static @NotNull Generator<MadTestingAction> getPatternInstanceOfGenerator(@NotNull PsiFile file) {
    InvokeIntention anyIntentionAroundInstanceOf = new InvokeIntentionAtElement(
      file, new JavaIntentionPolicy(), PsiInstanceOfExpression.class, stmt -> {
      PsiCodeBlock codeBlock = PsiTreeUtil.getParentOfType(stmt, PsiCodeBlock.class);
      if (codeBlock != null) {
        return codeBlock;
      }
      return stmt.getParent();
    });

    InvokeIntention replaceToPattern = new InvokeIntentionAtElement(file, new IntentionPolicy() {
      @Override
      protected boolean shouldSkipIntention(@NotNull String actionText) {
        return !actionText.matches("Replace '.+' with pattern variable");
      }
    }, f -> {
      Collection<PsiElement> targets = new ArrayList<>();
      for (PsiTypeCastExpression cast : PsiTreeUtil.findChildrenOfType(f, PsiTypeCastExpression.class)) {
        PsiInstanceOfExpression candidate = InstanceOfUtils.findPatternCandidate(cast);
        if (candidate != null) {
          PsiElement element = PsiUtil.skipParenthesizedExprUp(cast.getParent());
          if (element instanceof PsiLocalVariable) {
            targets.add(((PsiLocalVariable)element).getNameIdentifier());
          }
        }
      }
      return targets;
    });

    return Generator.sampledFrom(anyIntentionAroundInstanceOf, replaceToPattern, withWriteIntent(new StripTestDataMarkup(file)));
  }

  @Contract(pure = true)
  private static @NotNull Generator<IfCanBeSwitchActionOnFile> getIfCanBeSwitchGenerator(@NotNull PsiFile file) {
    return Generator.sampledFrom(new IfCanBeSwitchActionOnFile(file));
  }
}
