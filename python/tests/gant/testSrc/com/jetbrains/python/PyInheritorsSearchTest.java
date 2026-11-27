// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Components;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.search.PyClassInheritorsSearch;
import com.jetbrains.python.psi.stubs.PyClassNameIndex;
import org.junit.jupiter.api.Test;

import java.util.Collection;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inheritors")
@Subsystems.CodeInsight
@Components.Navigation
@Layers.Functional
public class PyInheritorsSearchTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/inheritors/");

  @Test
  public void testSimple() {
    setupProject();
    final PyClass pyClass = findClass("A");
    Collection<PyClass> inheritors = ReadAction.computeBlocking(() -> PyClassInheritorsSearch.search(pyClass, false).findAll());
    assertEquals(2, inheritors.size());
  }

  @Test
  public void testDeep() {
    setupProject();
    final PyClass pyClass = findClass("A");
    Collection<PyClass> inheritors = ReadAction.computeBlocking(() -> PyClassInheritorsSearch.search(pyClass, true).findAll());
    assertEquals(2, inheritors.size());
  }

  @Test
  public void testDotted() {
    setupProject();
    final PyClass pyClass = findClass("A");
    Collection<PyClass> inheritors = ReadAction.computeBlocking(() -> PyClassInheritorsSearch.search(pyClass, true).findAll());
    assertEquals(1, inheritors.size());
  }

  // PY-19461
  @Test
  public void testInheritorsWhenSuperClassImportedWithAs() {
    setupProject();
    final PyClass pyClass = findClass("C");
    final Collection<PyClass> inheritors = ReadAction.computeBlocking(() -> PyClassInheritorsSearch.search(pyClass, false).findAll());
    assertThat(inheritors).containsExactlyInAnyOrder(findClass("D"));
  }

  private void setupProject() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    String testName = py.get().getTestName(true);
    myFixture.copyDirectoryToProject(testName, "");
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(myFixture.getProject()).commitAllDocuments());
  }

  private PyClass findClass(final String name) {
    final Project project = py.get().getFixture().getProject();
    final Collection<PyClass> classes = ReadAction.computeBlocking(() -> PyClassNameIndex.find(name, project, false));
    assertEquals(1, classes.size());
    return classes.iterator().next();
  }
}
