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
import com.jetbrains.python.packaging.requirementsTxt.RequirementsTxtManipulationHelper;
import com.jetbrains.python.packaging.setupPy.SetupPyHelpers;
import com.jetbrains.python.project.PyProject;
import com.jetbrains.python.project.PyProjectRootsKt;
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
  public void testRequirementsTxtUpdating() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final PyProject pyProject = getPyProject();

    checkRequirements(PyPackageUtil.getRequirementsFromTxt(pyProject), 1);

    final Runnable addRequirement = () -> RequirementsTxtManipulationHelper.addToRequirementsTxt(
      myFixture.getProject(), PyPackageUtil.findRequirementsTxt(pyProject), "Markdown");
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), addRequirement);

    checkRequirements(PyPackageUtil.getRequirementsFromTxt(pyProject));
  }

  private void doTestSetupPyReading(boolean hasFile, boolean hasCall, boolean requires, boolean extrasRequire) {
    final PyProject pyProject = getPyProject();

    if (hasFile) {
      ReadAction.runBlocking(() -> assertTrue(PyPackageUtil.hasSetupPy(pyProject)));

      final PyFile setupPy = ReadAction.computeBlocking(() -> (PyFile)PyPackageUtil.findSetupPy(pyProject));
      assertNotNull(setupPy);

      if (hasCall) {
        ReadAction.runBlocking(() -> assertNotNull(SetupPyHelpers.findSetupCall(pyProject)));

        if (requires) {
          if (extrasRequire) {
            ReadAction.runBlocking(() -> {
              checkRequirements(SetupPyHelpers.parseSetupPy(setupPy), 0,
                                PyRequirementParser.fromText("Markdown\nNewDjango==1.3.1\nnumpy\nmynose\nr1\nr2\nr3\nr4"));
            });
          }
          else {
            final List<PyRequirement> actual = ReadAction.computeBlocking(() -> SetupPyHelpers.parseSetupPy(setupPy));
            assertEquals(PyRequirementParser.fromText("Markdown\nNewDjango==1.3.1\nnumpy\nmynose"), actual);
          }
        }
        else {
          final List<PyRequirement> requirements = ReadAction.computeBlocking(() -> SetupPyHelpers.parseSetupPy(setupPy));
          assertNotNull(requirements);
          assertThat(requirements).isEmpty();
        }

        if (extrasRequire) {
          final Map<String, List<PyRequirement>> extrasRequirements = ReadAction.computeBlocking(() -> SetupPyHelpers.findSetupPyExtrasRequire(setupPy));

          final ImmutableMap<String, List<PyRequirement>> expected = ImmutableMap.of(
            "e1", Collections.singletonList(PyRequirementsKt.pyRequirement("r1", null)),
            "e2", Collections.singletonList(PyRequirementsKt.pyRequirement("r2", null)),
            "e3", Arrays.asList(PyRequirementsKt.pyRequirement("r3", null), PyRequirementsKt.pyRequirement("r4", null))
          );

          assertEquals(expected, extrasRequirements);
        }
        else {
          ReadAction.runBlocking(() -> assertNull(SetupPyHelpers.findSetupPyExtrasRequire(setupPy)));
        }
      }
      else {
        ReadAction.runBlocking(() -> assertNull(SetupPyHelpers.findSetupCall(pyProject)));
        ReadAction.runBlocking(() -> assertNull(SetupPyHelpers.parseSetupPy(setupPy)));
      }
    }
    else {
      ReadAction.runBlocking(() -> {
        assertFalse(PyPackageUtil.hasSetupPy(pyProject));
        assertNull(PyPackageUtil.findSetupPy(pyProject));
        assertNull(SetupPyHelpers.findSetupCall(pyProject));
      });
    }
  }

  private void doTestRequirementsTxtReading(boolean hasFile, boolean hasRequirements) {
    final PyProject pyProject = getPyProject();

    if (hasFile) {
      assertTrue(PyPackageUtil.hasRequirementsTxt(pyProject));
      assertNotNull(PyPackageUtil.findRequirementsTxt(pyProject));

      if (hasRequirements) {
        checkRequirements(PyPackageUtil.getRequirementsFromTxt(pyProject));
      }
      else {
        final List<PyRequirement> requirements = PyPackageUtil.getRequirementsFromTxt(pyProject);
        assertNotNull(requirements);
        assertThat(requirements).isEmpty();
      }
    }
    else {
      assertFalse(PyPackageUtil.hasRequirementsTxt(pyProject));
      assertNull(PyPackageUtil.findRequirementsTxt(pyProject));
      assertNull(PyPackageUtil.getRequirementsFromTxt(pyProject));
    }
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

  private static @NotNull PyProject getPyProject() {
    final PyProject pyProject = PyProjectRootsKt.getPyProject(moduleFixture.get());
    assertNotNull(pyProject, "The module of the fixture is no Python project");
    return pyProject;
  }

  // PY-17241
  @Test
  public void testCollectingPackageNamesIgnoresExcludedDirectoriesWithSdkRoots() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    py.get().addExcludedRoot("env");
    final VirtualFile sdkRoot = myFixture.findFileInTempDir("env/site-packages");
    py.get().runWithAdditionalClassEntryInSdkRoots(sdkRoot, () -> {
      final List<String> collected = ReadAction.computeBlocking(() -> PyPackageUtil.getPackageNames(getPyProject()));
      assertThat(collected).containsExactlyInAnyOrder("project", "project.pkg");
    });
  }

  // PY-17241
  @Test
  public void testCollectingPackageNamesIgnoresChildrenOfDirectoriesWithoutInitPy() {
    final List<String> collected = ReadAction.computeBlocking(() -> PyPackageUtil.getPackageNames(getPyProject()));
    assertThat(collected).containsExactlyInAnyOrder("project", "project.pkg");
  }
}