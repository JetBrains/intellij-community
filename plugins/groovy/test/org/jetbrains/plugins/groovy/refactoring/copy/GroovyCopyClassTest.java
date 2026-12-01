// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.refactoring.copy;

import com.intellij.model.SymbolPointer;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.refactoring.copy.CopyClassesHandler;
import com.intellij.refactoring.modplan.ModPlan;
import com.intellij.refactoring.modplan.ModPlanExecutionResult;
import com.intellij.refactoring.modplan.ModPlanExecutor;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanRequest;
import com.intellij.refactoring.modplan.copy.ModPlanCopyOptions;
import com.intellij.refactoring.modplan.copy.ModPlanCopyRefactoring;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.plugins.groovy.util.TestUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class GroovyCopyClassTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture();
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);

  @BeforeEach
  void setUpTestDataPath() {
    codeInsightFixture.get().setTestDataPath(TestUtils.getAbsoluteTestDataPath() + "refactoring/copy/");
  }

  @Test
  public void testBetweenPackages() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String testName = myFixture.getTestName(false);
    myFixture.copyFileToProject(testName + ".groovy", "foo/" + testName + ".groovy");
    myFixture.addClass("package foo; public class Bar {}");
    myFixture.addClass("package bar; public class Bar {}");

    final PsiClass srcClass =
      ReadAction.computeBlocking(() -> myFixture.getJavaFacade().findClass("foo." + testName, GlobalSearchScope.allScope(myFixture.getProject())));
    assertTrue(ReadAction.computeBlocking(() -> CopyClassesHandler.canCopyClass(srcClass)));
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), (Computable<Collection<PsiFile>>)() -> {
        Map<PsiFile, PsiClass[]> map = Collections.singletonMap(srcClass.getNavigationElement().getContainingFile(), new PsiClass[]{srcClass});
        PsiDirectory dir = srcClass.getManager().findDirectory(myFixture.getTempDirFixture().getFile("bar"));
        return CopyClassesHandler.doCopyClasses(map, testName + "_after", dir, myFixture.getProject());
    });

    myFixture.checkResultByFile("bar/" + testName + "_after.groovy", testName + "_after.groovy", true);
  }

  @Test
  public void testCopyScript() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String testName = myFixture.getTestName(false);
    VirtualFile file = myFixture.copyFileToProject(testName + ".groovy", "foo/" + testName + ".groovy");
    ReadAction.runBlocking(() -> {
      PsiFile psiFile = myFixture.getPsiManager().findFile(file);
      //would be copied as file
      assertFalse(CopyClassesHandler.canCopyClass(myFixture.getJavaFacade().findClass("foo." + testName, GlobalSearchScope.allScope(myFixture.getProject()))));
      assertFalse(CopyClassesHandler.canCopyClass(psiFile));
    });
  }

  /** {@link #testBetweenPackages} on the ModPlan engine, with the same result. */
  @Test
  public void testBetweenPackagesOnModPlan() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyFileToProject("BetweenPackages.groovy", "foo/BetweenPackages.groovy");
    myFixture.addClass("package foo; public class Bar {}");
    myFixture.addClass("package bar; public class Bar {}");
    PsiClass srcClass = ReadAction.computeBlocking(() -> myFixture.findClass("foo.BetweenPackages"));

    copy(List.of(srcClass), optionsTo("bar").with(ModPlanCopyOptions.NEW_NAME, "BetweenPackages_after"));

    myFixture.checkResultByFile("bar/BetweenPackages_after.groovy", "BetweenPackages_after.groovy", true);
  }

  /**
   * As in {@link #testCopyScript}, the legacy copy takes a script for a file, since its class is synthetic: it copies the text, and
   * {@link com.intellij.psi.impl.file.JavaUpdateAddedFileProcessor} sets the package of the target directory. The ModPlan copy does the
   * same: the class {@code Foo} of the script is neither renamed nor rebound.
   */
  @Test
  public void testScriptIsCopiedAsAFileOnModPlan() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    VirtualFile file = myFixture.copyFileToProject("CopyScript.groovy", "foo/CopyScript.groovy");
    PsiFile psiFile = ReadAction.computeBlocking(() -> myFixture.getPsiManager().findFile(file));
    String originalText = ReadAction.computeBlocking(() -> psiFile.getText());

    copy(List.of(psiFile), optionsTo("bar"));

    assertEquals(originalText.replace("package foo", "package bar"), textOf("bar/CopyScript.groovy"));
  }

  /** A Groovy class and a Java class that refer to each other are copied together: each copy refers to the other copy. */
  @Test
  public void testGroovyAndJavaClassesCopiedTogetherOnModPlan() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile groovyFile = myFixture.addFileToProject("foo/A.groovy", "package foo\n\nclass A {\n  B b\n}\n");
    PsiFile javaFile = myFixture.addFileToProject("foo/B.java", "package foo;\n\npublic class B {\n  A a;\n}\n");

    copy(List.of(groovyFile, javaFile), optionsTo("bar"));

    assertEquals("package bar\n\nclass A {\n  B b\n}\n", textOf("bar/A.groovy"));
    assertEquals("package bar;\n\npublic class B {\n  A a;\n}\n", textOf("bar/B.java"));
  }

  private @NotNull ModPlanOptionValues optionsTo(@NotNull String directory) {
    VirtualFile root = codeInsightFixture.get().getTempDirFixture().getFile("");
    assertNotNull(root);
    return ModPlanOptionValues.EMPTY.with(ModPlanCopyOptions.TARGET_PATH, root.getUrl() + "/" + directory);
  }

  private void copy(@NotNull List<? extends PsiElement> subjects, @NotNull ModPlanOptionValues optionValues) {
    Project project = codeInsightFixture.get().getProject();
    ModPlan plan = ProgressManager.getInstance().runProcess(() -> ReadAction.computeBlocking(() -> {
      ModPlanRequest request = new ModPlanRequest(project, ContainerUtil.map(subjects, SymbolPointer::of), optionValues);
      assertTrue(ModPlanCopyRefactoring.getInstance().isSupported(request));
      return ModPlanCopyRefactoring.getInstance().plan(request);
    }), new EmptyProgressIndicator());
    ModPlan.AcceptedPlan acceptedPlan = assertInstanceOf(ModPlan.AcceptedPlan.class, plan);
    EdtTestUtil.runInEdtAndWait(() -> {
      assertInstanceOf(ModPlanExecutionResult.Applied.class, ModPlanExecutor.execute(acceptedPlan.getExecution(), true));
      FileDocumentManager.getInstance().saveAllDocuments();
    });
  }

  private @NotNull String textOf(@NotNull String path) {
    VirtualFile file = codeInsightFixture.get().getTempDirFixture().getFile(path);
    assertNotNull(file, "No file " + path);
    return ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(file).getText());
  }
}