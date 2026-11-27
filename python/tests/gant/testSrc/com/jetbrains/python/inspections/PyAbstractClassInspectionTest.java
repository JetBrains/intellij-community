// Copyright 2000-2017 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.inspections;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyInspectionTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyAbstractClassInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyAbstractClassInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspection = pyInspectionFixture(moduleFixture, PyAbstractClassInspection.class);

  @Test
  public void testAbstract() {
    inspection.get().doTest();
  }

  @Test
  public void testOverriddenAsField() {
    inspection.get().doTest();
  }

  // PY-38680
  @Test
  public void testClassWithMethodWhichRaisesNotImplementedErrorNotTreatedAsAbstract() {
    inspection.get().doTest();
  }

  // PY-16035
  @Test
  public void testHiddenForAbstractSubclassWithExplicitMetaclass() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> inspection.get().doTest());
  }

  // PY-16035
  @Test
  public void testHiddenForAbstractSubclassWithExplicitMetaclassPy3() {
    inspection.get().doTest();
  }

  // PY-16035
  @Test
  public void testHiddenForAbstractSubclassWithAbstractMethod() {
    inspection.get().doTest();
  }

  // PY-16776
  @Test
  public void testNotImplementedOverriddenInParent() {
    inspection.get().doTest();
  }

  @Test
  public void testConditionalRaiseReturnInIfPart() {
    inspection.get().doTest();
  }

  @Test
  public void testConditionalRaiseReturnInElsePart() {
    inspection.get().doTest();
  }

  @Test
  public void testConditionalRaiseNestedIfs() {
    inspection.get().doTest();
  }

  @Test
  public void testConditionalRaiseReturnInElifPart() {
    inspection.get().doTest();
  }

  // PY-25624
  @Test
  public void testConditionalRaiseNoReturn() {
    inspection.get().doTest();
  }

  // PY-26300
  @Test
  public void testOverriddenAsFieldInAncestor() {
    inspection.get().doTest();
  }

  // PY-26628
  @Test
  public void testTypingProtocolSubclass() {
    inspection.get().doTest();
  }

  // PY-30789
  @Test
  public void testHiddenForAbstractSubclassWithABCSuperclass() {
    inspection.get().doMultiFileTest();
  }

  // PY-12132
  @Test
  public void testInstantiateAbstractClass() {
    inspection.get().doTest();
  }

  // PY-12132
  @Test
  public void testInstantiateAbstractClass2() {
    inspection.get().doTest();
  }

  // PY-12132
  @Test
  public void testInstantiateAbstractClass3() {
    inspection.get().doTest();
  }

  // PY-12132
  @Test
  public void testAbstractMethodInNonAbstractClass() {
    inspection.get().doTest();
  }
}