// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.codeInsight.actions;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.lang.LanguageFormatting;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileTypes.PlainTextLanguage;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.codeStyle.CodeStyleManager;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.SearchScope;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Set;

import static com.intellij.psi.search.GlobalSearchScopesCore.directoryScope;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.moduleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.sourceRootFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ReformatFilesWithFiltersTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private static final TestFixture<Module> moduleFixture = moduleFixture(projectFixture);

  private final TestFixture<PsiDirectory> sourceRootFixture = sourceRootFixture(moduleFixture, false, tempPathFixture(null, "IJ", "src"));

  private static final String TEMP_DIR_NAME = "dir";
  private PsiDirectory myWorkingDirectory;

  private MockCodeStyleManager myMockCodeStyleManager;

  @BeforeEach
  void setUp(@TestDisposable Disposable testRootDisposable) {
    Project project = projectFixture.get();
    myWorkingDirectory = TestFileStructure.createDirectory(project, sourceRootFixture.get().getVirtualFile(), TEMP_DIR_NAME);

    myMockCodeStyleManager = new MockCodeStyleManager();
    ServiceContainerUtil.replaceService(project, CodeStyleManager.class, myMockCodeStyleManager, testRootDisposable);

    LanguageFormatting.INSTANCE.addExplicitExtension(PlainTextLanguage.INSTANCE, new MockPlainTextFormattingModelBuilder(),
                                                     testRootDisposable);
  }

  @Test
  public void testReformatWithoutMask() {
    TestFileStructure fileTree = new TestFileStructure(moduleFixture.get(), myWorkingDirectory);

    PsiFile java1 = fileTree.addTestFile("Test.java", "empty content");
    PsiFile java2 = fileTree.addTestFile("Pair.java", "empty content");
    PsiFile java3 = fileTree.addTestFile("Pair2.java", "empty content");

    PsiFile php = fileTree.addTestFile("Test.phpMask", "empty content");
    PsiFile js = fileTree.addTestFile("Test.jsMask", "empty content");

    reformatDirectoryWithFileMask(myWorkingDirectory, null);
    assertWasFormatted(java1, java2, java3, php, js);
  }

  @Test
  public void testFormatByOnlyOneMask() {
    TestFileStructure fileTree = new TestFileStructure(moduleFixture.get(), myWorkingDirectory);

    PsiFile java1 = fileTree.addTestFile("Test.java", "empty content");
    PsiFile java2 = fileTree.addTestFile("Pair.java", "empty content");
    PsiFile java3 = fileTree.addTestFile("Pair2.java", "empty content");

    PsiFile php = fileTree.addTestFile("Test.phpMask", "empty content");
    PsiFile js = fileTree.addTestFile("Test.jsMask", "empty content");

    reformatDirectoryWithFileMask(myWorkingDirectory, "*.java");
    assertWasFormatted(java1, java2, java3);
    assertWasNotFormatted(php, js);

    reformatDirectoryWithFileMask(myWorkingDirectory, "*.jsMask");
    assertWasFormatted(js);
    assertWasNotFormatted(java1, java2, java3, php);

  }

  @Test
  public void testFormatByMultiMask() {
    TestFileStructure fileTree = new TestFileStructure(moduleFixture.get(), myWorkingDirectory);

    PsiFile java1 = fileTree.addTestFile("Test.java", "empty content");
    PsiFile java2 = fileTree.addTestFile("Pair.java", "empty content");
    PsiFile java3 = fileTree.addTestFile("Pair2.java", "empty content");

    PsiFile php1 = fileTree.addTestFile("Test.phpMask", "empty content");
    PsiFile php2 = fileTree.addTestFile("Test2.phpMask", "empty content");

    PsiFile js1 = fileTree.addTestFile("Test1.jsMask", "empty content");
    PsiFile js2 = fileTree.addTestFile("Test2.jsMask", "empty content");
    PsiFile js3 = fileTree.addTestFile("Test3.jsMask", "empty content");

    PsiFile py1 = fileTree.addTestFile("Test1.pyMask", "empty content");
    PsiFile py2 = fileTree.addTestFile("Test2.pyMask", "empty content");
    PsiFile py3 = fileTree.addTestFile("Test3.pyMask", "empty content");

    reformatDirectoryWithFileMask(myWorkingDirectory, "*.jsMask, *.java");
    assertWasFormatted(js1, js2, js3, java1, java2, java3);
    assertWasNotFormatted(php1, php2, py1, py2, py3);

    reformatDirectoryWithFileMask(myWorkingDirectory, "*.phpMask, *.jsMask");
    assertWasFormatted(js1, js2, js3, php1, php2);
    assertWasNotFormatted(java1, java2, java3, py1, py2, py3);

    reformatDirectoryWithFileMask(myWorkingDirectory, "*.jsMask, *.phpMask, *.java");
    assertWasFormatted(js1, js2, js3, php1, php2, java1, java2, java3);
    assertWasNotFormatted(py1, py2, py3);

    reformatDirectoryWithFileMask(myWorkingDirectory, "*.jsMask, *.phpMask, *.java, *.pyMask");
    assertWasFormatted(js1, js2, js3, php1, php2, java1, java2, java3, py1, py2, py3);

    reformatDirectoryWithFileMask(myWorkingDirectory, "*.jsp, *.dartMask");
    assertWasNotFormatted(js1, js2, js3, php1, php2, java1, java2, java3, py1, py2, py3);
  }

  @Test
  public void testDirectoryScope() {
    TestFileStructure fileTree = new TestFileStructure(moduleFixture.get(), myWorkingDirectory);
    PsiFile java1 = fileTree.addTestFile("Test1.java", "empty content");
    PsiFile php1 = fileTree.addTestFile("Pair1.phpMask", "empty content");
    PsiFile js1 = fileTree.addTestFile("Pair1.jsMask", "empty content");

    PsiDirectory outer = fileTree.createDirectoryAndMakeItCurrent("toFormat");
    PsiFile java2 = fileTree.addTestFile("Test2.java", "empty content");
    PsiFile php2 = fileTree.addTestFile("Pair2.phpMask", "empty content");
    PsiFile js2 = fileTree.addTestFile("Pair2.jsMask", "empty content");

    PsiDirectory inner = fileTree.createDirectoryAndMakeItCurrent("toFormat");
    PsiFile java3 = fileTree.addTestFile("Test3.java", "empty content");
    PsiFile php3 = fileTree.addTestFile("Pair3.phpMask", "empty content");
    PsiFile js3 = fileTree.addTestFile("Pair3.jsMask", "empty content");


    reformatDirectoryWithScopeFilter(myWorkingDirectory, directoryScope(outer, true));
    assertWasFormatted(java2, php2, js2, java3, php3, js3);
    assertWasNotFormatted(java1, php1, js1);


    reformatDirectoryWithScopeFilter(myWorkingDirectory, directoryScope(outer, false));
    assertWasFormatted(java2, php2, js2);
    assertWasNotFormatted(java1, php1, js1, java3, php3, js3);


    reformatDirectoryWithScopeFilter(myWorkingDirectory, directoryScope(inner, true));
    assertWasFormatted(java3, php3, js3);
    assertWasNotFormatted(java1, php1, js1, java2, php2, js2);

    reformatDirectoryWithScopeFilter(myWorkingDirectory, directoryScope(myWorkingDirectory, false).union(directoryScope(inner, false)));
    assertWasFormatted(java3, php3, js3, java1, php1, js1);
    assertWasNotFormatted(java2, php2, js2);
  }

  @Test
  public void testDirectoryScopeWithMask() {
    TestFileStructure fileTree = new TestFileStructure(moduleFixture.get(), myWorkingDirectory);
    PsiFile java1 = fileTree.addTestFile("Test1.java", "empty content");
    PsiFile php1 = fileTree.addTestFile("Pair1.phpMask", "empty content");
    PsiFile js1 = fileTree.addTestFile("Pair1.jsMask", "empty content");

    PsiDirectory outer = fileTree.createDirectoryAndMakeItCurrent("toFormat");
    PsiFile java2 = fileTree.addTestFile("Test2.java", "empty content");
    PsiFile php2 = fileTree.addTestFile("Pair2.phpMask", "empty content");
    PsiFile js2 = fileTree.addTestFile("Pair2.jsMask", "empty content");

    PsiDirectory inner = fileTree.createDirectoryAndMakeItCurrent("toFormat");
    PsiFile java3 = fileTree.addTestFile("Test3.java", "empty content");
    PsiFile php3 = fileTree.addTestFile("Pair3.phpMask", "empty content");
    PsiFile js3 = fileTree.addTestFile("Pair3.jsMask", "empty content");


    reformatDirectory(myWorkingDirectory, "*.jsMask", directoryScope(outer, true));
    assertWasFormatted(js2, js3);
    assertWasNotFormatted(java1, php1, js1, java2, php2, java3, php3);

    reformatDirectory(myWorkingDirectory, "*.jsMask", directoryScope(myWorkingDirectory, false));
    assertWasFormatted(js1);
    assertWasNotFormatted(js2, js3, java1, php1, java2, php2, java3, php3);

    reformatDirectory(myWorkingDirectory, "*.java, *.phpMask", directoryScope(myWorkingDirectory, false).union(directoryScope(inner, false)));
    assertWasFormatted(java1, php1, java3, php3);
    assertWasNotFormatted(java2, php2, js1, js2, js3);
  }

  @Test
  public void testIDEA126830() {
    TestFileStructure fileTree = new TestFileStructure(moduleFixture.get(), myWorkingDirectory);

    fileTree.createDirectoryAndMakeItCurrent("src");
    PsiFile java2 = fileTree.addTestFile("Test2.tj", "empty content");
    PsiFile php2 = fileTree.addTestFile("Pair2.phpMask", "empty content");
    PsiFile js2 = fileTree.addTestFile("Pair2.jsMask", "empty content");

    PsiDirectory test = fileTree.createDirectoryAndMakeItCurrent("test");
    PsiFile testJava1 = fileTree.addTestFile("testJava1.tj", "empty content");
    PsiFile testPhp1 = fileTree.addTestFile("testPhp1.phpMask", "empty content");
    PsiFile testJs1 = fileTree.addTestFile("testJs1.jsMask", "empty content");

    GlobalSearchScope testScope = directoryScope(test, true);

    reformatAndOptimize(myWorkingDirectory, testScope);
    assertWasFormatted(testJava1, testPhp1, testJs1);
    assertWasNotFormatted(java2, php2, js2);
  }

  @Test
  public void testRunOptimizeOnDirectoryMustDrillDownAllSourceDirsInsideButIgnoreExcluded() throws IOException {
    Disposable earlyDisposable = Disposer.newDisposable();
    try {
      VirtualFile root = WriteAction.computeAndWait(()-> ModuleRootManager.getInstance(moduleFixture.get()).getContentRoots()[0].getParent().createChildDirectory(null, "root"));

      PsiTestUtil.addContentRoot(moduleFixture.get(), root);
      Disposer.register(earlyDisposable, ()->PsiTestUtil.removeContentEntry(moduleFixture.get(), root));
      assertFalse(ReadAction.computeBlocking(() -> ProjectRootManager.getInstance(projectFixture.get()).getFileIndex().isInSourceContent(root)));
      assertTrue(ReadAction.computeBlocking(() -> ProjectRootManager.getInstance(projectFixture.get()).getFileIndex().isInContent(root)));

      PsiManager psiManager = PsiManager.getInstance(projectFixture.get());
      PsiDirectory workDir = ReadAction.computeBlocking(() -> psiManager.findDirectory(root));

      VirtualFile src = WriteAction.computeAndWait(() -> root.createChildDirectory(null, "src"));
      PsiTestUtil.addSourceRoot(moduleFixture.get(), src);
      Disposer.register(earlyDisposable, ()->PsiTestUtil.removeSourceRoot(moduleFixture.get(), src));

      VirtualFile A = WriteAction.computeAndWait(() -> src.createChildData(null, "A.java"));

      VirtualFile excluded = WriteAction.computeAndWait(() -> src.createChildDirectory(null, "excluded"));
      PsiTestUtil.addExcludedRoot(moduleFixture.get(), excluded);
      Disposer.register(earlyDisposable, () -> PsiTestUtil.removeExcludedRoot(moduleFixture.get(), excluded));

      VirtualFile B = WriteAction.computeAndWait(() -> excluded.createChildData(null, "B.java"));

      GlobalSearchScope testScope = directoryScope(workDir, true);

      reformatAndOptimize(workDir, testScope);
      assertWasFormatted(ReadAction.computeBlocking(() -> psiManager.findFile(A)));
      assertWasNotFormatted(ReadAction.computeBlocking(() -> psiManager.findFile(B)));
    }
    finally {
      Disposer.dispose(earlyDisposable);
    }
  }

  public void assertWasFormatted(PsiFile... files) {
    final Set<PsiFile> formattedFiles = myMockCodeStyleManager.getFormattedFiles();
    for (PsiFile file : files) {
      assertTrue(formattedFiles.contains(file), file.getName() + " should be formatted");
    }
  }

  public void assertWasNotFormatted(PsiFile... files) {
    final Set<PsiFile> formattedFiles = myMockCodeStyleManager.getFormattedFiles();
    for (PsiFile file : files) {
      assertTrue(!formattedFiles.contains(file), file.getName() + " should not be formatted");
    }
  }

  public void reformatDirectoryWithFileMask(@NotNull PsiDirectory directory, @Nullable String mask) {
    reformatDirectory(directory, mask, null);
  }

  public void reformatDirectoryWithScopeFilter(@NotNull PsiDirectory directory, @Nullable SearchScope scope) {
    reformatDirectory(directory, null, scope);
  }

  public void reformatWithRearrange(@NotNull PsiDirectory directory, @Nullable SearchScope scope) {
    myMockCodeStyleManager.clearFormattedFiles();
    AbstractLayoutCodeProcessor processor = new ReformatCodeProcessor(projectFixture.get(), directory, true, false);
    ReformatCodeAction.registerScopeFilter(processor, scope);

    AbstractLayoutCodeProcessor rearrangeProcessor = new RearrangeCodeProcessor(processor);
    runInEdtAndWait(() -> rearrangeProcessor.run());
  }

  private void reformatAndOptimize(@NotNull PsiDirectory workingDirectory, @NotNull GlobalSearchScope scope) {
    myMockCodeStyleManager.clearFormattedFiles();
    AbstractLayoutCodeProcessor processor = new ReformatCodeProcessor(projectFixture.get(), workingDirectory, true, false);
    ReformatCodeAction.registerScopeFilter(processor, scope);

    AbstractLayoutCodeProcessor optimizeProcessor = new OptimizeImportsProcessor(processor);
    runInEdtAndWait(() -> optimizeProcessor.run());
  }

  public void reformatDirectory(@NotNull PsiDirectory directory, @Nullable String mask, @Nullable SearchScope scope) {
    myMockCodeStyleManager.clearFormattedFiles();

    ReformatCodeProcessor processor = new ReformatCodeProcessor(projectFixture.get(), directory, true, false);
    ReformatCodeAction.registerFileMaskFilter(processor, mask);
    ReformatCodeAction.registerScopeFilter(processor, scope);

    runInEdtAndWait(() -> processor.run());
  }
}
