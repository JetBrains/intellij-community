// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.intentions;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PyPsiBundle;
import com.jetbrains.python.allure.Components;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyIntentionTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyIntentionTestFixtures.pyIntentionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

/**
 * Tests for PyFStringToTStringIntention
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/intentions/PyFStringToTStringIntentionTest")
@Subsystems.CodeInsight
@Components.Intentions
@Layers.Functional
public class PyFStringToTStringIntentionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyIntentionTestFixture> intention = pyIntentionFixture(moduleFixture);

  @Test
  public void testSimpleFString() {
    doFStringToTStringTest();
  }

  @Test
  public void testMultilineFString() {
    doFStringToTStringTest();
  }

  @Test
  public void testFStringInsideTString() {
    doFStringToTStringTest();
  }

  @Test
  public void testSimpleTString() {
    doTStringToFStringTest();
  }

  @Test
  public void testNotAvailableForRegularString() {
    doNegativeTest();
  }

  @Test
  public void testNotAvailableForDocstring() {
    doNegativeTest();
  }

  @Test
  public void testRawFString() {
    doFStringToTStringTest();
  }

  @Test
  public void testUppercaseFStringPrefix() {
    doFStringToTStringTest();
  }

  @Test
  public void testNotAvailableBefore314() {
    intention.get().runWithLanguageLevel(LanguageLevel.PYTHON310, this::doNegativeTest);
  }

  private void doFStringToTStringTest() {
    intention.get().doTest(PyPsiBundle.message("INTN.convert.f.string.to.t.string"), LanguageLevel.getLatest());
  }

  private void doTStringToFStringTest() {
    intention.get().doTest(PyPsiBundle.message("INTN.convert.t.string.to.f.string"), LanguageLevel.getLatest());
  }

  private void doNegativeTest() {
    intention.get().doNegativeTest(PyPsiBundle.message("INTN.convert.f.string.to.t.string"));
  }
}
