// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.formatting;

import com.intellij.application.options.CodeStyle;
import com.intellij.application.options.codeStyle.excludedFiles.GlobPatternDescriptor;
import com.intellij.application.options.codeStyle.excludedFiles.NamedScopeDescriptor;
import com.intellij.codeInsight.actions.DirectoryFormattingOptions;
import com.intellij.codeInsight.actions.ReformatCodeAction;
import com.intellij.codeInsight.actions.TextRangeType;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiManager;
import com.intellij.psi.codeStyle.CodeStyleSettings;
import com.intellij.psi.search.SearchScope;
import com.intellij.psi.search.scope.packageSet.NamedScope;
import com.intellij.psi.search.scope.packageSet.NamedScopeManager;
import com.intellij.psi.search.scope.packageSet.NamedScopesHolder;
import com.intellij.psi.search.scope.packageSet.PackageSet;
import com.intellij.psi.search.scope.packageSet.PackageSetFactory;
import com.intellij.psi.search.scope.packageSet.ParsingException;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.HeavyTestHelper;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;

import static com.intellij.formatting.FileSetTestUtil.createFile;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.moduleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class ExcludedFilesFormatterTest {
  @SuppressWarnings("deprecation")
  private final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<Module> moduleFixture = moduleFixture(projectFixture);
  private final TestFixture<Path> projectStructureDirFixture = tempPathFixture();

  public static final String UNFORMATTED_SAMPLE = "<a><b></b></a>";
  public static final String FORMATTED_SAMPLE = "<a>\n    <b></b>\n</a>";

  @BeforeEach
  void setUp() {
    Project project = projectFixture.get();
    CodeStyle.setTemporarySettings(project, CodeStyle.createTestSettings());
    IndexingTestUtil.waitUntilIndexesAreReady(project);
  }

  @Test
  public void testSimpleNoExclusions() throws IOException {
    PsiTestUtil.addContentRoot(moduleFixture.get(), PlatformTestUtil.getOrCreateProjectBaseDir(projectFixture.get()));
    VirtualFile f1 = createFile(projectFixture.get(), "src/f1.xml", UNFORMATTED_SAMPLE);
    VirtualFile f2 = createFile(projectFixture.get(), "src/subdir/f2.xml", UNFORMATTED_SAMPLE);
    formatProjectFiles(false, false);
    assertFormatted(f1);
    assertFormatted(f2);
  }

  @Test
  public void testPatternExclusions() throws IOException {
    PsiTestUtil.addContentRoot(moduleFixture.get(), PlatformTestUtil.getOrCreateProjectBaseDir(projectFixture.get()));
    addPatternExclusions("*2.xml", "test/*");
    VirtualFile f1 = createFile(projectFixture.get(), "src/f1.xml", UNFORMATTED_SAMPLE);
    VirtualFile f2 = createFile(projectFixture.get(), "src/subdir/f2.xml", UNFORMATTED_SAMPLE);
    VirtualFile f3 = createFile(projectFixture.get(), "src/subdir/test/f3.xml", UNFORMATTED_SAMPLE);
    formatProjectFiles(false, false);
    assertFormatted(f1);
    assertUnformatted(f2);
    assertUnformatted(f3);
  }

  @Test
  public void testProjectScopeExclusions() throws Exception {
    createTestProjectStructure();
    VirtualFile srcRoot = createFile(projectFixture.get(), "src/");
    PsiTestUtil.addSourceRoot(ModuleManager.getInstance(projectFixture.get()).getModules()[0], srcRoot);
    VirtualFile f1 = createFile(projectFixture.get(), "src/f1.xml", UNFORMATTED_SAMPLE);
    VirtualFile f2 = createFile(projectFixture.get(), "src/subdir/f2.xml", UNFORMATTED_SAMPLE);
    VirtualFile f3 = createFile(projectFixture.get(), "src/subdir/test/f3.xml", UNFORMATTED_SAMPLE);
    NamedScopesHolder localHolder = NamedScopeManager.getInstance(projectFixture.get());
    createScope(localHolder, "testScope", "file:*2.xml");
    CodeStyle.getSettings(projectFixture.get()).getExcludedFiles().addDescriptor(new NamedScopeDescriptor("testScope"));
    try {
      formatProjectFiles(false, false);
      assertFormatted(f1);
      assertUnformatted(f2);
      assertFormatted(f3);
    }
    finally {
      localHolder.removeAllSets();
    }
  }

  @Test
  public void testGlobalScopeExclusions() throws Exception {
    createTestProjectStructure();
    VirtualFile srcRoot = createFile(projectFixture.get(), "src/");
    PsiTestUtil.addSourceRoot(ModuleManager.getInstance(projectFixture.get()).getModules()[0], srcRoot);
    VirtualFile f1 = createFile(projectFixture.get(), "src/f1.xml", UNFORMATTED_SAMPLE);
    VirtualFile f2 = createFile(projectFixture.get(), "src/subdir/f2.xml", UNFORMATTED_SAMPLE);
    VirtualFile f3 = createFile(projectFixture.get(), "src/subdir/test/f3.xml", UNFORMATTED_SAMPLE);
    NamedScopesHolder appHolder = NamedScopeManager.getInstance(ProjectManager.getInstance().getDefaultProject());
    @SuppressWarnings("unused") NamedScope testScope = createScope(appHolder, "testScope", "file:*2.xml");
    CodeStyle.getSettings(projectFixture.get()).getExcludedFiles().addDescriptor(new NamedScopeDescriptor("testScope"));
    try {
      formatProjectFiles(false, false);
      assertFormatted(f1);
      assertUnformatted(f2);
      assertFormatted(f3);
    }
    finally {
      appHolder.removeAllSets();
    }
  }

  @Test
  public void testNonExistentScope() throws Exception {
    createTestProjectStructure();
    VirtualFile srcRoot = createFile(projectFixture.get(), "src/");
    PsiTestUtil.addSourceRoot(ModuleManager.getInstance(projectFixture.get()).getModules()[0], srcRoot);
    VirtualFile f1 = createFile(projectFixture.get(), "src/f1.xml", UNFORMATTED_SAMPLE);
    VirtualFile f2 = createFile(projectFixture.get(), "src/subdir/f2.xml", UNFORMATTED_SAMPLE);
    VirtualFile f3 = createFile(projectFixture.get(), "src/subdir/test/f3.xml", UNFORMATTED_SAMPLE);
    NamedScopeDescriptor nonExistentContainer = new NamedScopeDescriptor("nonExistentScope");
    nonExistentContainer.setPattern("file:*2.xml");
    CodeStyle.getSettings(projectFixture.get()).getExcludedFiles().addDescriptor(nonExistentContainer);
    formatProjectFiles(false, false);
    assertFormatted(f1);
    assertUnformatted(f2);
    assertFormatted(f3);
  }

  private void createTestProjectStructure() {
    Project project = projectFixture.get();
    HeavyTestHelper.createTestProjectStructure(moduleFixture.get(), null, projectStructureDirFixture.get(), true);
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(project).commitAllDocuments());
  }

  private static @NotNull NamedScope createScope(@NotNull NamedScopesHolder holder, @NotNull String name, @NotNull String pattern)
    throws ParsingException {
    PackageSet fileSet = PackageSetFactory.getInstance().compile(pattern);
    NamedScope scope = holder.createScope(name, fileSet);
    holder.addScope(scope);
    return scope;
  }

  private void addPatternExclusions(String @NotNull ... patterns) {
    CodeStyleSettings settings = CodeStyle.getSettings(projectFixture.get());
    for (String pattern : patterns) {
      settings.getExcludedFiles().addDescriptor(new GlobPatternDescriptor(pattern));
    }
  }

  private static void assertFormatted(@NotNull VirtualFile file) {
    Document document = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(file));
    assertEquals(FORMATTED_SAMPLE, document.getText());
  }

  private static void assertUnformatted(@NotNull VirtualFile file) {
    Document document = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(file));
    assertEquals(UNFORMATTED_SAMPLE, document.getText());
  }

  private void formatProjectFiles(boolean optimizeImports, boolean rearrangeCode) {
    Project project = projectFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      final PsiDirectory psiDirectory = PsiManager.getInstance(project).findDirectory(PlatformTestUtil.getOrCreateProjectBaseDir(project));
      ReformatCodeAction.reformatDirectory(
        project,
        psiDirectory,
        new DirectoryFormattingOptions() {
          @Override
          public boolean isIncludeSubdirectories() {
            return true;
          }

          @Nullable
          @Override
          public String getFileTypeMask() {
            return null;
          }

          @Nullable
          @Override
          public SearchScope getSearchScope() {
            return null;
          }

          @Override
          public TextRangeType getTextRangeType() {
            return TextRangeType.WHOLE_FILE;
          }

          @Override
          public boolean isOptimizeImports() {
            return optimizeImports;
          }

          @Override
          public boolean isRearrangeCode() {
            return rearrangeCode;
          }
        }
      );
      FileDocumentManager.getInstance().saveAllDocuments();
    });
  }
}
