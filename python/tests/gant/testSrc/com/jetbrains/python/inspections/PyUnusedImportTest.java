// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.inspections;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.inspections.unresolvedReference.PyUnresolvedReferencesInspection;
import com.jetbrains.python.psi.LanguageLevel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/unusedImport")
@Subsystems.Inspections
@Layers.Functional
public class PyUnusedImportTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py =
    pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/inspections/unusedImport/");

  // PY-3626
  @Test
  public void testModuleAndSubmodule() {
    doTest("py3626.py");
  }

  // PY-3201
  @Test
  public void testSubpackageInInitPy() {
    doTest("package1/__init__.py");
  }

  // PY-5589
  @Test
  public void testUnusedPackageAndSubmodule() {
    doTest("test1.py");
  }

  // PY-5621
  @Test
  public void testUnusedSubmodule() {
    doTest("test1.py");
  }

  // PY-6380
  @Test
  public void testUnusedAfterStarImport() {
    doTest("test1.py");
  }

  // PY-10667
  @Test
  public void testUsedLastImport() {
    doTest("test1.py");
  }

  @Test
  public void testUnresolvedModule() {
    doTest("test.py");
  }

  //PY-20075
  @Test
  public void testMultipleSubmodules() {
    doTest("test1.py");
  }

  // PY-6955
  @Test
  public void testUnusedUnresolvedPackageImported() {
    doTest();
  }

  // PY-11472
  @Test
  public void testUnusedImportBeforeStarImport() {
    doTest("a.py");
  }

  @Test
  public void testFromImportToContainingFile2() {  // PY-5945
    doTest("p1/m1.py");
  }

  // PY-2668
  @Test
  public void testUnusedImportsInPackage() {
    doTest("p1/__init__.py");
  }

  @Test
  public void testConditionalImports() { // PY-983
    doTest("a.py");
  }

  // PY-13585
  @Test
  public void testUnusedImportBeforeStarDunderAll() {
    doTest("a.py");
  }

  @Test
  public void testDunderAll() {
    doTest("a.py");
  }

  @Test
  public void testImportExceptImportError() {
    doTest();
  }

  // PY-83075
  @Test
  public void testInjectedImportUsage() {
    doTest("injectedImportUsage.py");
  }

  // PY-22620
  @Test
  public void testTupleTypeCommentsUseImportsFromTyping() {
    doTest();
  }

  // PY-18521
  @Test
  public void testFunctionTypeCommentUsesImportsFromTyping() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON34, this::doTest);
  }

  // PY-76922
  @Test
  public void testAnnotationWithQuotedIntersectionUsesImportsFromTyping() {
    doTest();
  }

  @Test
  public void testSuppressedForUnreachableCode() {
    doTest();
  }

  private void doTest() {
    doTest(py.get().getTestName(true) + ".py");
  }

  private void doTest(@NotNull String filename) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject(py.get().getTestName(true), "");
    myFixture.configureFromTempProjectFile(filename);
    myFixture.enableInspections(PyUnusedImportsInspection.class, PyUnresolvedReferencesInspection.class);
    myFixture.checkHighlighting(true, false, true);
  }
}
