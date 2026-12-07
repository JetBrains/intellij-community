/*
 * Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
 */
package com.intellij.lang.properties;

import com.intellij.ide.projectView.impl.AbstractProjectViewPane;
import com.intellij.ide.projectView.impl.GroupByTypeComparator;
import com.intellij.lang.properties.projectView.ResourceBundleGrouper;
import com.intellij.lang.properties.psi.PropertiesFile;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.projectView.TestProjectTreeStructure;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.util.ArrayList;
import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@TestApplication
public class PropertiesProjectViewTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private TestProjectTreeStructure myStructure;
  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true);
    myFixture.setTestDataPath(PluginPathManager.getPluginHomePath("properties") + "/tests/testData/propertiesFile/projectView");
    myStructure = new TestProjectTreeStructure(myFixture.getProject(), myFixture.getTestRootDisposable());
  }

  @Test
  public void testBundle() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyDirectoryToProject(testName, testName);
    final AbstractProjectViewPane pane = setupPane(true);

    String structure = """
      -Project
       -PsiDirectory: src
        -PsiDirectory: bundle
         yyy.properties
         -Resource Bundle 'xxx'
          xxx.properties
          xxx_en.properties
          xxx_ru_RU.properties
         X.txt
       +External Libraries
      """;
    assertTreeEqual(pane, structure);
  }

  @Test
  public void testStandAlone() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyDirectoryToProject(testName, testName);
    final AbstractProjectViewPane pane = setupPane(true);

    String structure = """
      -Project
       -PsiDirectory: src
        -PsiDirectory: standAlone
         a.properties
         xxx.properties
         xxx2.properties
         yyy.properties
         X.txt
       +External Libraries
      """;

    assertTreeEqual(pane, structure);
  }

  @Test
  public void testSortByType() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyDirectoryToProject(testName, testName);
    AbstractProjectViewPane pane = setupPane(true);

    String structure = """
      -Project
       -PsiDirectory: src
        -PsiDirectory: sortByType
         a.properties
         xxx2.properties
         yyy.properties
         -Resource Bundle 'xxx'
          xxx.properties
          xxx_en.properties
         X.txt
       +External Libraries
      """;

    assertTreeEqual(pane, structure);

    pane = setupPane(false);

    structure = """
      -Project
       -PsiDirectory: src
        -PsiDirectory: sortByType
         a.properties
         X.txt
         -Resource Bundle 'xxx'
          xxx.properties
          xxx_en.properties
         xxx2.properties
         yyy.properties
       +External Libraries
      """;

    assertTreeEqual(pane, structure);
  }

  @Test
  public void testCustomBundle() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyDirectoryToProject(testName, testName);
    List<PropertiesFile> customBundleFiles = new ArrayList<>(2);
    ReadAction.run(() -> PropertiesReferenceManager.getInstance(myFixture.getProject()).processAllPropertiesFiles((baseName, propertiesFile) -> {
      customBundleFiles.add(propertiesFile);
      return true;
    }));
    ResourceBundleManager.getInstance(myFixture.getProject()).combineToResourceBundle(customBundleFiles, "some");

    final AbstractProjectViewPane pane = setupPane(true);
    String structure = """
      -Project
       -PsiDirectory: src
        -PsiDirectory: customBundle
         -PsiDirectory: dev
          some.dev.properties (custom RB: some)
         -PsiDirectory: prod
          some.prod.properties (custom RB: some)
       +External Libraries
      """;

    assertTreeEqual(pane, structure);
  }

  @Test
  public void testFewBundles() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyDirectoryToProject(testName, testName);
    List<PropertiesFile> customBundleFiles = new ArrayList<>(2);
    ReadAction.run(() -> PropertiesReferenceManager.getInstance(myFixture.getProject()).processAllPropertiesFiles((baseName, propertiesFile) -> {
      if (baseName.contains("custom")) {
        customBundleFiles.add(propertiesFile);
      }
      return true;
    }));
    ResourceBundleManager.getInstance(myFixture.getProject()).combineToResourceBundle(customBundleFiles, "custom");

    final AbstractProjectViewPane pane = setupPane(true);
    String structure = """
      -Project
       -PsiDirectory: src
        -PsiDirectory: fewBundles
         -PsiDirectory: dev
          custom.prod.properties (custom RB: custom)
         custom.dev.properties (custom RB: custom)
         xxx.properties
         -Resource Bundle 'a'
          a.properties
          a_en.properties
         -Resource Bundle 'b'
          b.properties
          b_fr.properties
       +External Libraries
      """;

    assertTreeEqual(pane, structure);
  }

  private AbstractProjectViewPane setupPane(final boolean sortByType) {
    Project project = codeInsightFixture.get().getProject();
    return EdtTestUtil.runInEdtAndGet(() -> {
      myStructure.setProviders(new ResourceBundleGrouper(project));
      final AbstractProjectViewPane pane = myStructure.createPane();
      pane.installComparator(new GroupByTypeComparator(sortByType));
      PropertiesReferenceManager.getInstance(project).processAllPropertiesFiles((baseName, propertiesFile) -> {
        pane.select(propertiesFile, propertiesFile.getVirtualFile(), sortByType);
        return true;
      });

      PlatformTestUtil.waitWhileBusy(pane.getTree());
      PlatformTestUtil.expandAll(pane.getTree());
      return pane;
    });
  }

  /**
   * Checks the tree of {@code pane}. The module directory takes the place of the {@code src} directory in {@code structure}.
   */
  private void assertTreeEqual(AbstractProjectViewPane pane, String structure) {
    String moduleDirName = codeInsightFixture.get().getTempDirFixture().getFile("").getName();
    String expected = structure.replace(" -PsiDirectory: src\n", " -PsiDirectory: " + moduleDirName + "\n");
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.assertTreeEqual(pane.getTree(), expected));
  }
}
