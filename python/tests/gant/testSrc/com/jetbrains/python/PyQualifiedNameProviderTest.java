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
package com.jetbrains.python;

import com.intellij.idea.TestFor;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.actions.PyQualifiedNameProvider;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * @author Mikhail Golubev
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/qualifiedName")
@Subsystems.CodeInsight
@Layers.Functional
public class PyQualifiedNameProviderTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/qualifiedName");

  @Test
  public void testTopLevelFunctionReference() {
    doDirectoryTest("a/b/c/module.py", "a.b.c.module.func");
  }

  @Test
  public void testTopLevelClassReference() {
    doDirectoryTest("pkg/subpkg/mod.py",  "pkg.subpkg.mod.MyClass");
  }

  @Test
  public void testNestedClassReference() {
    doDirectoryTest("pkg/subpkg/mod.py", "pkg.subpkg.mod.MyClass.Nested");
  }

  @Test
  public void testMethodReference() {
    doDirectoryTest("pkg/subpkg/mod.py", "pkg.subpkg.mod.MyClass.method");
  }

  // builtins must be qualified with the `builtins.` module prefix.
  @TestFor(issues = "PY-87879")
  @Test
  public void testBuiltinClassReference() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText("a.py", "x: in<caret>t = 1");
    final String actualQualifiedName = ReadAction.computeBlocking(() -> new PyQualifiedNameProvider().getQualifiedName(myFixture.getElementAtCaret()));
    assertEquals("builtins.int", actualQualifiedName);
  }

  @Test
  public void testBuiltinFunctionReference() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText("a.py", "le<caret>n([])");
    final String actualQualifiedName = ReadAction.computeBlocking(() -> new PyQualifiedNameProvider().getQualifiedName(myFixture.getElementAtCaret()));
    assertEquals("builtins.len", actualQualifiedName);
  }

  private void doDirectoryTest(@NotNull String targetFile, @NotNull String expectedQualifiedName) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject(py.get().getTestName(true), "");
    myFixture.configureByFile(targetFile);
    ReadAction.runBlocking(() -> {
      final PsiElement target = myFixture.getElementAtCaret();
      final PyQualifiedNameProvider provider = new PyQualifiedNameProvider();
      final String actualQualifiedName = provider.getQualifiedName(myFixture.getElementAtCaret());
      assertEquals(expectedQualifiedName, actualQualifiedName);
      final PsiElement element = provider.qualifiedNameToElement(expectedQualifiedName, myFixture.getProject());
      assertEquals(target, element);
    });
  }
}
