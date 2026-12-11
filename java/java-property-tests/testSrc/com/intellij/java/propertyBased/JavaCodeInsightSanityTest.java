// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.propertyBased;

import com.intellij.application.options.CodeStyle;
import com.intellij.codeInsight.daemon.impl.quickfix.AddTypeCastFix;
import com.intellij.extapi.psi.StubBasedPsiElementBase;
import com.intellij.java.analysis.JavaAnalysisBundle;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.projectRoots.impl.JavaAwareProjectJdkTableImpl;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.util.RecursionManager;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiDisjunctionType;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiTypeCastExpression;
import com.intellij.psi.codeStyle.CodeStyleSettings;
import com.intellij.psi.codeStyle.JavaCodeStyleSettings;
import com.intellij.psi.impl.source.PsiEnumConstantImpl;
import com.intellij.psi.util.PsiTypesUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.SkipSlowTestLocally;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.testFramework.propertyBased.ActionOnFile;
import com.intellij.testFramework.propertyBased.CheckHighlighterConsistency;
import com.intellij.testFramework.propertyBased.DeleteRange;
import com.intellij.testFramework.propertyBased.InsertLineComment;
import com.intellij.testFramework.propertyBased.InvokeCompletion;
import com.intellij.testFramework.propertyBased.InvokeIntention;
import com.intellij.testFramework.propertyBased.MadTestingAction;
import com.intellij.testFramework.propertyBased.MadTestingUtil;
import com.intellij.testFramework.propertyBased.StripTestDataMarkup;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.jetCheck.Generator;
import org.jetbrains.jetCheck.PropertyChecker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static com.intellij.testFramework.propertyBased.MadTestingUtil.withWriteIntent;

@SkipSlowTestLocally
@TestApplication
public class JavaCodeInsightSanityTest {
  private static final TestFixture<LightJavaProject> projectFixture =
    lightJavaProjectFixture(LightJavaCodeInsightFixtureTestCase.JAVA_LATEST_WITH_LATEST_JDK);
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);

  @BeforeEach
  void setUp() {
    RecursionManager.disableMissedCacheAssertions(codeInsightFixture.get().getTestRootDisposable());
  }

  @AfterEach
  void tearDown() {
    // remove jdk if it was created during highlighting to avoid leaks
    JavaAwareProjectJdkTableImpl.removeInternalJdkInTests();
  }

  @Test
  public void testRandomActivity() {
    enableInspections();
    Function<PsiFile, Generator<? extends MadTestingAction>> fileActions =
      file -> Generator.sampledFrom(new InvokeIntention(file, new JavaPreviewIntentionPolicy()),
                                    new InvokeCompletion(file, new JavaCompletionPolicy()),
                                    withWriteIntent(new StripTestDataMarkup(file)),
                                    withWriteIntent(new DeleteRange(file)),
                                    withWriteIntent(new IntroduceVariableActionOnFile(file)));
    EdtTestUtil.runInEdtAndWait(() -> PropertyChecker.checkScenarios(actionsOnJavaFiles(fileActions)), false);
  }

  private static void checkScenarios(Supplier<MadTestingAction> scenarios) {
    EdtTestUtil.runInEdtAndWait(() -> PropertyChecker.checkScenarios(scenarios));
  }

  private void enableInspections() {
    MadTestingUtil.enableAllInspections(codeInsightFixture.get().getProject(), JavaLanguage.INSTANCE, "GrazieInspection", "GrazieStyle");
  }

  @Test
  public void testPreserveComments() {
    boolean oldSettings = getJavaSettings().ENABLE_JAVADOC_FORMATTING;
    try {
      getJavaSettings().ENABLE_JAVADOC_FORMATTING = false;
      enableInspections();
      Function<PsiFile, Generator<? extends MadTestingAction>> fileActions =
        file -> Generator.sampledFrom(new InvokeIntention(file, new JavaCommentingStrategy()),
                                      withWriteIntent(new InsertLineComment(file, "//simple end comment\n")));
      EdtTestUtil.runInEdtAndWait(() -> PropertyChecker.checkScenarios(actionsOnJavaFiles(fileActions)), false);
    }
    finally {
      getJavaSettings().ENABLE_JAVADOC_FORMATTING = oldSettings;
    }
  }

  private JavaCodeStyleSettings getJavaSettings() {
    CodeStyleSettings rootSettings = CodeStyle.getSettings(codeInsightFixture.get().getProject());
    return rootSettings.getCommonSettings(JavaLanguage.INSTANCE).getRootSettings().getCustomSettings(JavaCodeStyleSettings.class);
  }

  @Test
  public void testRemoveRedundantCast() {
    enableInspections();
    Function<PsiFile, Generator<? extends MadTestingAction>> fileActions =
      file -> Generator.sampledFrom(new InvokeIntentionAtElement(file, new JavaIntentionPolicy() {
                                      @Override
                                      protected boolean shouldSkipIntention(@NotNull String actionText) {
                                        return !actionText.equals(JavaAnalysisBundle.message("inspection.redundant.cast.remove.quickfix"));
                                      }
                                    }, PsiTypeCastExpression.class, Function.identity()),
                                    withWriteIntent(new InsertTypeCastCommand(file)));
    Supplier<MadTestingAction> scenarios = actionsOnJavaFiles(fileActions);
    EdtTestUtil.runInEdtAndWait(() -> PropertyChecker.customized()
      .withIterationCount(50)
      .checkScenarios(scenarios), false);
  }

  /**
   * The test is disabled, as we have no resources to monitor and fix the parentheses issues
   */
  public void _testParenthesesDontChangeIntention() {
    enableInspections();
    Function<PsiFile, Generator<? extends MadTestingAction>> fileActions =
      file -> Generator.sampledFrom(new InvokeIntention(file, new JavaParenthesesPolicy()), withWriteIntent(new StripTestDataMarkup(file)));
    EdtTestUtil.runInEdtAndWait(() -> PropertyChecker.checkScenarios(actionsOnJavaFiles(fileActions)), false);
  }

  private @NotNull Supplier<MadTestingAction> actionsOnJavaFiles(Function<PsiFile, Generator<? extends MadTestingAction>> fileActions) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    return MadTestingUtil.actionsOnFileContents(myFixture, PathManager.getHomePath(), f -> f.getName().endsWith(".java"),
                                                f -> {
                                                  ProjectFileIndex projectFileIndex =
                                                    ProjectRootManager.getInstance(myFixture.getProject()).getFileIndex();
                                                  return projectFileIndex.isInSource(f.getVirtualFile()) &&
                                                         !f.getVirtualFile().getPath().contains("testData");
                                                },
                                                fileActions);
  }

  public void _testGenerator() {
    MadTestingUtil.testFileGenerator(new File(PathManager.getHomePath()), f -> f.getName().endsWith(".java"), 10000, System.out);
  }

  @Test
  public void testReparse() {
    checkScenarios(actionsOnJavaFiles(MadTestingUtil::randomEditsWithReparseChecks));
  }

  @Test
  public void testIncrementalHighlighterUpdate() {
    checkScenarios(actionsOnJavaFiles(CheckHighlighterConsistency.randomEditsWithHighlighterChecks));
  }

  @Test
  public void testPsiAccessors() {
    checkScenarios(actionsOnJavaFiles(
      MadTestingUtil.randomEditsWithPsiAccessorChecks(
        method ->
          method.getName().equals("getElementType") && method.getDeclaringClass().equals(StubBasedPsiElementBase.class) ||
          method.getName().equals("getOrCreateInitializingClass") && method.getDeclaringClass().equals(PsiEnumConstantImpl.class)
      )
    ));
  }

  private static final class InsertTypeCastCommand extends ActionOnFile {
    private InsertTypeCastCommand(PsiFile file) {
      super(file);
    }

    @Override
    public void performCommand(@NotNull Environment env) {
      PsiDocumentManager.getInstance(getProject()).commitDocument(getDocument());

      int randomOffset = generatePsiOffset(env, null);
      PsiElement leaf = getFile().findElementAt(randomOffset);

      if (leaf != null) {
        List<PsiElement> elementsToWrap = new JavaParenthesesPolicy().getElementsToWrap(leaf);
        if (elementsToWrap.isEmpty()) return;
        PsiElement expr = env.generateValue(Generator.sampledFrom(elementsToWrap).noShrink(), null);
        if (!(expr instanceof PsiExpression)) return;
        PsiType type = ((PsiExpression)expr).getType();
        if (type == null || type instanceof PsiDisjunctionType || !PsiTypesUtil.isDenotableType(type, expr)) return; //accept cast in expression statement
        env.logMessage("Inserting cast '" +
                       StringUtil.escapeStringCharacters("(" + type.getCanonicalText() + ")") +
                       "' at " +
                       MadTestingUtil.getPositionDescription(expr.getTextOffset(), getDocument()));
        Runnable runnable = () -> AddTypeCastFix.addTypeCast(getProject(), (PsiExpression)expr, type);
        WriteCommandAction.runWriteCommandAction(getProject(), runnable);
      }
    }
  }
}
