/*
 * Copyright 2000-2015 JetBrains s.r.o.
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
package com.jetbrains.python.pyi;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.util.QualifiedName;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Components;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyMultiFileResolveTestFixture;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.psi.resolve.QualifiedNameFinder;
import com.jetbrains.python.psi.stubs.PyClassNameIndex;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyResolveTestFixtures.pyMultiFileResolveFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/pyi/resolve")
@Subsystems.CodeInsight
@Components.Stubs
@Layers.Functional
public class PyiResolveTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyMultiFileResolveTestFixture> resolve =
    pyMultiFileResolveFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/pyi/resolve");

  @Test
  public void testClassInsidePyiFile() {
    resolve.get().assertResolvesTo(PyClass.class, "C");
  }

  @Test
  public void testBuiltinInt() {
    resolve.get().assertResolvesTo(PyClass.class, "int");
  }

  @Test
  public void testFromPyiToClassInPy() {
    resolve.get().assertResolvesTo(PyClass.class, "C");
  }

  @Test
  public void testModuleAttribute() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
  }

  // PY-21231
  @Test
  public void testModuleAttributePyiOverPy() {
    final PsiElement result = resolve.get().doResolve();
    assertInstanceOf(PyTargetExpression.class, result);
    final PyTargetExpression target = (PyTargetExpression)result;
    assertEquals("foo", target.getName());
    final PsiFile containingFile = target.getContainingFile();
    assertInstanceOf(PyiFile.class, containingFile);
  }

  // PY-21231
  @Test
  public void testGenericAttribute() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
  }

  @Test
  public void testForwardReference() {
    resolve.get().assertResolvesTo(PyClass.class, "C");
  }

  @Test
  public void testCanonicalName() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    myFixture.copyDirectoryToProject(resolve.get().getTestName(true), "");
    Project project = myFixture.getProject();
    ReadAction.runBlocking(() -> {
      PyClass exportedClass = assertThat(PyClassNameIndex.findByQualifiedName("pkg.mod.Exported", project, 
                                                                                    GlobalSearchScope.allScope(project))).singleElement().actual();
      QualifiedName exportedCanonicalImportPath = QualifiedNameFinder.findCanonicalImportPath(exportedClass, null);
      assertEquals(QualifiedName.fromDottedString("pkg"), exportedCanonicalImportPath);

      PyClass internalClass = assertThat(PyClassNameIndex.findByQualifiedName("pkg.mod.Internal", project, 
                                                                                    GlobalSearchScope.allScope(project))).singleElement().actual();
      QualifiedName internalCanonicalImportPath = QualifiedNameFinder.findCanonicalImportPath(internalClass, null);
      assertEquals(QualifiedName.fromDottedString("pkg.mod"), internalCanonicalImportPath);
    });
  }

  // PY-77940
  @Test
  public void testUnderscoredName() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "_Placeholder");
  }
}
