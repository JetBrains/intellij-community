// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.properties;

import com.intellij.lang.FileASTNode;
import com.intellij.lang.properties.codeInspection.unused.UnusedPropertyInspection;
import com.intellij.lang.properties.psi.PropertiesFile;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.LibraryOrderEntry;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.roots.OrderEntry;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiReference;
import com.intellij.psi.search.searches.ReferencesSearch;
import com.intellij.testFramework.DumbModeTestUtils;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Collection;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSourceRootCodeInsightFixture;
import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSharedModuleProjectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.disposableFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.testNameFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class PropertiesHighlightingTest {
  private static final TestFixture<Project> projectFixture = javaSharedModuleProjectFixture();

  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture =
    javaSourceRootCodeInsightFixture(projectFixture, PluginPathManager.getPluginHomePath("java-i18n") + "/testData/highlighting");
  private final TestFixture<String> testName = testNameFixture(false);
  private final TestFixture<Disposable> disposableFixture = disposableFixture();

  private void doTest(boolean checkWarnings) {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(testName.get() + ".properties");
    myFixture.checkHighlighting(checkWarnings, false, false);
  }

  @Test
  public void testDuplicate() { doTest(false); }

  @Test
  public void testUnused() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(new UnusedPropertyInspection());
    myFixture.addClass("class C { String s = \"used.prop\"; }");
    doTest(true);
  }

  @Test
  public void testUnusedFileFilter() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    UnusedPropertyInspection inspection = new UnusedPropertyInspection();
    inspection.fileNameMask = ".*Bundle\\.properties";
    myFixture.enableInspections(inspection);
    myFixture.addClass("class C { String s = \"used.prop\"; }");
    doTest(true);
  }

  @Test
  public void testInvalidEscapeSequenceFix() {
    doQuickFixTest();
  }

  @Test
  public void testInvalidEscapeSequenceFixDumbMode() {
    CodeInsightTestFixtureImpl.mustWaitForSmartMode(false, disposableFixture.get());
    DumbModeTestUtils.runInDumbModeSynchronously(projectFixture.get(), () -> { doQuickFixTest(); });
  }

  private void doQuickFixTest() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("before" + testName.get() + ".properties");
    myFixture.launchAction(myFixture.findSingleIntention(PropertiesBundle.message("unescape")));
    myFixture.checkResultByFile("after" + testName.get() + ".properties");
  }

  @Test
  public void testPropertyUsedInLibrary() throws IOException {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    Project project = projectFixture.get();
    Module module = myFixture.getModule();
    myFixture.enableInspections(new UnusedPropertyInspection());

    PsiTestUtil.removeAllRoots(module, ModuleRootManager.getInstance(module).getSdk());
    try {
      String libDir = myFixture.getTempDirFixture().findOrCreateDir("lib").getPath();
      PsiTestUtil.addLibrary(module, "someLib", libDir, new String[]{""}, new String[]{""});
      PsiTestUtil.addSourceContentToRoots(module, myFixture.getTempDirFixture().findOrCreateDir("src"));

      VirtualFile usage = myFixture.addFileToProject("lib/C.java", "class C { String s = \"used.prop\"; }").getVirtualFile();
      myFixture.addFileToProject("lib/original.properties", "used.prop=xxx");

      ProjectFileIndex index = ProjectFileIndex.getInstance(project);
      assertTrue(index.isInLibrarySource(usage));
      assertTrue(index.isInLibraryClasses(usage));
      assertFalse(index.isInSourceContent(usage));

      // noinspection UnusedDeclaration
      FileASTNode node = ReadAction.computeBlocking(() -> PsiManager.getInstance(project).findFile(usage).getNode()); // load tree before assertions are enabled

      myFixture.configureFromExistingVirtualFile(myFixture.copyFileToProject("Unused.properties", "src/a.properties"));
      myFixture.checkHighlighting(true, false, false);

      IProperty property = ReadAction.computeBlocking(() -> ((PropertiesFile)myFixture.getFile()).getProperties().get(1));
      assertEquals("used.prop", ReadAction.computeBlocking(() -> property.getName()));
      Collection<PsiReference> references = ReadAction.computeBlocking(() -> ReferencesSearch.search(property.getPsiElement()).findAll());
      assertEquals(1, references.size(), references.toString());
      PsiReference reference = references.iterator().next();
      assertEquals(usage, ReadAction.computeBlocking(() -> reference.getElement().getContainingFile().getVirtualFile()));
    }
    finally {
      ModuleRootModificationUtil.updateModel(module, model -> {
        for (OrderEntry entry : model.getOrderEntries()) {
          if (entry instanceof LibraryOrderEntry libraryEntry && "someLib".equals(libraryEntry.getLibraryName())) {
            model.removeOrderEntry(entry);
          }
        }
        for (var contentEntry : model.getContentEntries()) {
          model.removeContentEntry(contentEntry);
        }
      });
    }
  }

  @Test
  public void testOk() { doTest(false); }
  @Test
  public void testInvalidEscape() { doTest(true); }
}
