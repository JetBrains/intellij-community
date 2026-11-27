// Copyright 2000-2017 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.inspections;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyInspectionTestFixture;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyProtectedMemberInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyProtectedMemberInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspectionFixture =
    pyInspectionFixture(moduleFixture, PyProtectedMemberInspection.class);

  @Test
  public void testTruePositive() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testTruePositiveInClass() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testTrueNegative() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testDoubleUnderscore() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testOuterClass() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testSelfField() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testTest() {
    inspectionFixture.get().getFixture().configureByFile("packages/unittest/unittest.py");
    inspectionFixture.get().doTest();
  }

  @Test
  public void testNamedTuple() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testFromImport() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testAnnotation() {
    CodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();
    PyProtectedMemberInspection inspection = new PyProtectedMemberInspection();
    inspection.ignoreAnnotations = true;
    myFixture.enableInspections(inspection);
    final PsiFile currentFile = myFixture.configureByFile(inspectionFixture.get().getTestFilePath());
    myFixture.checkHighlighting(true, false, true);
    inspectionFixture.get().assertSdkRootsNotParsed(currentFile);
  }

  //PY-14234
  @Test
  public void testImportFromTheSamePackage() {
    inspectionFixture.get().doMultiFileTest("my_package/my_public_module.py");
  }

  @Test
  public void testModule() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-14056
  @Test
  public void testDunderAll() {
    inspectionFixture.get().doMultiFileTest();
  }

  @Test
  public void testClassInAnotherModule() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-26112
  @Test
  public void testMemberResolvedToStub() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-27148
  @Test
  public void testTypingNamedTuple() {
    inspectionFixture.get().doTest();
  }

  // PY-26139
  @Test
  public void testProtectedModuleInSamePackage() {
    inspectionFixture.get().doMultiFileTest("my_package/module2.py");
  }

  // PY-26139
  @Test
  public void testProtectedModuleInPackageAbove() {
    inspectionFixture.get().doMultiFileTest("my_package/my_subpackage/module2.py");
  }

  // PY-32485
  @Test
  public void testProtectedMemberOfSameFileClass() {
    // created file should be considered as located inside a package so Python 3 is used here
    inspectionFixture.get().doTestByText("""
                   class A:
                       def __init__(self, arg):
                           self._arg = arg

                       def _f(self):
                           return self._arg

                   a = A(1)
                   print(<weak_warning descr="Access to a protected member _arg of a class">a._arg</weak_warning>)
                   print(<weak_warning descr="Access to a protected member _f of a class">a._f</weak_warning>())""");
  }
}
