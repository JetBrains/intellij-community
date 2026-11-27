// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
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

import java.util.List;

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

/**
 * Legacy, use a `PyCodeInsightTestCase` suite instead.
 * <p>
 * Purely Python 2 related tests, safe to delete without a second thought if we drop Python 2 support.
 * <p>
 * This class runs at {@link LanguageLevel#PYTHON27} (see {@link #getProjectDescriptor()}). All
 * Python-3-relevant value from these tests is being migrated to the modern inline-assertion type
 * tests under {@code com.jetbrains.python.types} (a {@code PyCodeInsightTestCase} suite); whatever
 * remains here is Python-2-specific (e.g. {@code str}/{@code unicode}, old-style classes,
 * {@code long})
 * <p>
 * NOTE: upon removal, remove the corresponding python fixtures
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyTypeCheckerInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyTypeCheckerInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture, LanguageLevel.PYTHON27);
  private final TestFixture<PyInspectionTestFixture> inspection =
    pyInspectionFixture(moduleFixture, PyTypeCheckerInspection.class, List.of(), false);

  @Test
  public void testNotImportedClassInDocString() {
    inspection.get().doMultiFileTest();
  }

  @Test
  public void testCallableInstanceAgainstCallable() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON35, () -> inspection.get().doTest());
  }

  // PY-38412
  @Test
  public void testTypedDictInStub() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(), () -> inspection.get().doMultiFileTest());
  }

}
