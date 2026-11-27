/*
 * Copyright 2000-2016 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.jetbrains.python.packaging;

import com.google.common.collect.ImmutableMap;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.python.requirements.PyRequirementsKt;
import com.intellij.python.requirements.parser.PyRequirementParser;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyProjectStructureTestUtilKt;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyCallExpression;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PyFile;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.PackagingRequirements
@Layers.Functional
public class PyPackageUtilTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @BeforeEach
  void setUp() {
    CodeInsightTestFixture myFixture = py.get().getFixture();

    myFixture.copyDirectoryToProject("packaging/PyPackageUtil/" + py.get().getTestName(false), "");
    PyProjectStructureTestUtilKt.awaitPythonInterpreters(myFixture.getProject());
  }

  @Test
  public void testAbsentSetupPyReading() {
    doTestSetupPyReading(false, false, false, false);
  }

  @Test
  public void testAbsentSetupCallReading() {
    doTestSetupPyReading(true, false, false, false);
  }

  @Test
  public void testAbsentSetupPyRequiresReading() {
    doTestSetupPyReading(true, true, false, false);
  }

  @Test
  public void testSetupPyReading() {
    doTestSetupPyReading(true, true, true, false);
  }

  @Test
  public void testSetupPyExtrasReading() {
    doTestSetupPyReading(true, true, true, true);
  }

  @Test
  public void testAbsentRequirementsTxtReading() {
    doTestRequirementsTxtReading(false, false);
  }

  @Test
  public void testEmptyRequirementsTxtReading() {
    doTestRequirementsTxtReading(true, false);
  }

  @Test
  public void testRequirementsTxtReading() {
    doTestRequirementsTxtReading(true, true);
  }

  @Test
  public void testAbsentSetupPyUpdating() {
    doTestUselessRequirementsTxtOrSetupPyUpdating(false);
  }

  @Test
  public void testAbsentSetupCallUpdating() {
    doTestUselessRequirementsTxtOrSetupPyUpdating(false);
  }

  @Test
  public void testDistutilsSetupPyRequiresIntroduction() {
    doTestSetupPyRequiresIntroduction("requires");
  }

  @Test
  public void testSetuptoolsSetupPyRequiresIntroduction() {
    doTestSetupPyRequiresIntroduction("install_requires");
  }

  @Test
  public void testSetuptoolsSetupPyTupleRequiresAppending() {
    doTestSetupPyRequiresAppending("('NewDjango==1.3.1',)", "('NewDjango==1.3.1', 'Markdown')");
  }

  @Test
  public void testSetuptoolsSetupPyStringRequiresAppending() {
    doTestSetupPyRequiresAppending("'NewDjango==1.3.1'", "['NewDjango==1.3.1', 'Markdown']");
  }

  @Test
  public void testAbsentRequirementsTxtUpdating() {
    doTestUselessRequirementsTxtOrSetupPyUpdating(true);
  }

  @Test
  public void testRequirementsTxtUpdating() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final Module module = myFixture.getModule();

    checkRequirements(PyPackageUtil.getRequirementsFromTxt(module), 1);

    WriteCommandAction.runWriteCommandAction(myFixture.getProject(),
                                             () -> PyPackageUtil.addRequirementToTxtOrSetupPy(module, "Markdown", LanguageLevel.PYTHON34));

    checkRequirements(PyPackageUtil.getRequirementsFromTxt(module));
  }

  private void doTestSetupPyReading(boolean hasFile, boolean hasCall, boolean requires, boolean extrasRequire) {
    final Module module = py.get().getFixture().getModule();

    if (hasFile) {
      ReadAction.runBlocking(() -> assertTrue(PyPackageUtil.hasSetupPy(module)));

      final PyFile setupPy = ReadAction.computeBlocking(() -> PyPackageUtil.findSetupPy(module));
      assertNotNull(setupPy);

      if (hasCall) {
        ReadAction.runBlocking(() -> assertNotNull(PyPackageUtil.findSetupCall(module)));

        if (requires) {
          if (extrasRequire) {
            ReadAction.runBlocking(() -> {
              checkRequirements(PyPackageUtil.findSetupPyRequires(module), 0,
                                PyRequirementParser.fromText("Markdown\nNewDjango==1.3.1\nnumpy\nmynose\nr1\nr2\nr3\nr4"));
            });
          }
          else {
            ReadAction.runBlocking(() -> checkRequirements(PyPackageUtil.findSetupPyRequires(module)));
          }
        }
        else {
          final List<PyRequirement> requirements = ReadAction.computeBlocking(() -> PyPackageUtil.findSetupPyRequires(module));
          assertNotNull(requirements);
          assertThat(requirements).isEmpty();
        }

        if (extrasRequire) {
          final Map<String, List<PyRequirement>> extrasRequirements = ReadAction.computeBlocking(() -> PyPackageUtil.findSetupPyExtrasRequire(module));

          final ImmutableMap<String, List<PyRequirement>> expected = ImmutableMap.of(
            "e1", Collections.singletonList(PyRequirementsKt.pyRequirement("r1", null)),
            "e2", Collections.singletonList(PyRequirementsKt.pyRequirement("r2", null)),
            "e3", Arrays.asList(PyRequirementsKt.pyRequirement("r3", null), PyRequirementsKt.pyRequirement("r4", null))
          );

          assertEquals(expected, extrasRequirements);
        }
        else {
          ReadAction.runBlocking(() -> assertNull(PyPackageUtil.findSetupPyExtrasRequire(module)));
        }
      }
      else {
        ReadAction.runBlocking(() -> assertNull(PyPackageUtil.findSetupCall(module)));
        ReadAction.runBlocking(() -> assertNull(PyPackageUtil.findSetupPyRequires(module)));
      }
    }
    else {
      ReadAction.runBlocking(() -> {
        assertFalse(PyPackageUtil.hasSetupPy(module));
        assertNull(PyPackageUtil.findSetupPy(module));
        assertNull(PyPackageUtil.findSetupCall(module));
        assertNull(PyPackageUtil.findSetupPyRequires(module));
      });
    }
  }

  private void doTestRequirementsTxtReading(boolean hasFile, boolean hasRequirements) {
    final Module module = py.get().getFixture().getModule();

    if (hasFile) {
      assertTrue(PyPackageUtil.hasRequirementsTxt(module));
      assertNotNull(PyPackageUtil.findRequirementsTxt(module));

      if (hasRequirements) {
        checkRequirements(PyPackageUtil.getRequirementsFromTxt(module));
      }
      else {
        final List<PyRequirement> requirements = PyPackageUtil.getRequirementsFromTxt(module);
        assertNotNull(requirements);
        assertThat(requirements).isEmpty();
      }
    }
    else {
      assertFalse(PyPackageUtil.hasRequirementsTxt(module));
      assertNull(PyPackageUtil.findRequirementsTxt(module));
      assertNull(PyPackageUtil.getRequirementsFromTxt(module));
    }
  }

  private void doTestUselessRequirementsTxtOrSetupPyUpdating(boolean isRequirementsTxt) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final Module module = myFixture.getModule();

    ReadAction.runBlocking(() -> assertNull(isRequirementsTxt ? PyPackageUtil.getRequirementsFromTxt(module) : PyPackageUtil.findSetupPyRequires(module)));

    WriteCommandAction.runWriteCommandAction(myFixture.getProject(),
                                             () -> PyPackageUtil.addRequirementToTxtOrSetupPy(module, "Markdown", LanguageLevel.PYTHON34));

    ReadAction.runBlocking(() -> assertNull(isRequirementsTxt ? PyPackageUtil.getRequirementsFromTxt(module) : PyPackageUtil.findSetupPyRequires(module)));
  }

  private static void checkRequirements(@Nullable List<PyRequirement> actual) {
    checkRequirements(actual, 0);
  }

  private static void checkRequirements(@Nullable List<PyRequirement> actual, int fromIndex) {
    final List<PyRequirement> expected = PyRequirementParser.fromText("Markdown\nNewDjango==1.3.1\nnumpy\nmynose");
    checkRequirements(actual, fromIndex, expected);
  }

  private static void checkRequirements(@Nullable List<PyRequirement> actual, int fromIndex, List<PyRequirement> expected) {
    assertThat(expected.subList(fromIndex, expected.size())).containsExactlyInAnyOrderElementsOf(actual);
  }

  private void doTestSetupPyRequiresIntroduction(@NotNull String keyword) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final Module module = myFixture.getModule();

    checkSetupArgumentText(module, keyword, null);
    ReadAction.runBlocking(() -> checkRequirements(PyPackageUtil.findSetupPyRequires(module), 2));

    final Runnable introduceRequires = () -> PyPackageUtil.addRequirementToTxtOrSetupPy(module, "NewDjango==1.3.1", LanguageLevel.PYTHON34);
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), introduceRequires);

    checkSetupArgumentText(module, keyword, "['NewDjango==1.3.1']");
    ReadAction.runBlocking(() -> checkRequirements(PyPackageUtil.findSetupPyRequires(module), 1));

    final Runnable updateRequires = () -> PyPackageUtil.addRequirementToTxtOrSetupPy(module, "Markdown", LanguageLevel.PYTHON34);
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), updateRequires);

    checkSetupArgumentText(module, keyword, "['NewDjango==1.3.1', 'Markdown']");

    final List<PyRequirement> actual = ReadAction.computeBlocking(() -> PyPackageUtil.findSetupPyRequires(module));
    final List<PyRequirement> expected = PyRequirementParser.fromText("NewDjango==1.3.1\nMarkdown\nnumpy\nmynose");
    assertEquals(expected, actual);
  }

  private void doTestSetupPyRequiresAppending(@NotNull String argumentBefore, @NotNull String argumentAfter) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final Module module = myFixture.getModule();

    checkSetupArgumentText(module, "install_requires", argumentBefore);
    ReadAction.runBlocking(() -> checkRequirements(PyPackageUtil.findSetupPyRequires(module), 1));

    final Runnable appendToRequires = () -> PyPackageUtil.addRequirementToTxtOrSetupPy(module, "Markdown", LanguageLevel.PYTHON34);
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), appendToRequires);

    checkSetupArgumentText(module, "install_requires", argumentAfter);

    final List<PyRequirement> actual = ReadAction.computeBlocking(() -> PyPackageUtil.findSetupPyRequires(module));
    final List<PyRequirement> expected = PyRequirementParser.fromText("NewDjango==1.3.1\nMarkdown\nnumpy\nmynose");
    assertThat(expected).containsExactlyInAnyOrderElementsOf(actual);
  }

  private static void checkSetupArgumentText(@NotNull Module module, @NotNull String keyword, @Nullable String text) {
    final PyCallExpression setupCall = ReadAction.computeBlocking(() -> PyPackageUtil.findSetupCall(module));
    assertNotNull(setupCall);

    final PyExpression argument = ReadAction.computeBlocking(() -> setupCall.getKeywordArgument(keyword));

    if (text == null) {
      assertNull(argument);
    }
    else {
      assertNotNull(argument);
      ReadAction.runBlocking(() -> assertEquals(text, argument.getText()));
    }
  }

  // PY-17241
  @Test
  public void testCollectingPackageNamesIgnoresExcludedDirectoriesWithSdkRoots() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    py.get().addExcludedRoot("env");
    final VirtualFile sdkRoot = myFixture.findFileInTempDir("env/site-packages");
    py.get().runWithAdditionalClassEntryInSdkRoots(sdkRoot, () -> {
      final List<String> collected = ReadAction.computeBlocking(() -> PyPackageUtil.getPackageNames(myFixture.getModule()));
      assertThat(collected).containsExactlyInAnyOrder("project", "project.pkg");
    });
  }

  // PY-17241
  @Test
  public void testCollectingPackageNamesIgnoresChildrenOfDirectoriesWithoutInitPy() {
    final List<String> collected = ReadAction.computeBlocking(() -> PyPackageUtil.getPackageNames(py.get().getFixture().getModule()));
    assertThat(collected).containsExactlyInAnyOrder("project", "project.pkg");
  }
}