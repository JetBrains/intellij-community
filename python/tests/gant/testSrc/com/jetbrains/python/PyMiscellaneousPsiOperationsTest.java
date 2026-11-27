/*
 * Copyright 2000-2017 JetBrains s.r.o.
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

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiComment;
import com.intellij.psi.util.QualifiedName;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyElementGenerator;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFromImportStatement;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyImportElement;
import com.jetbrains.python.psi.PyNamedParameter;
import com.jetbrains.python.psi.PyQualifiedExpression;
import com.jetbrains.python.psi.impl.PyPsiUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertIterableEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * @author Mikhail Golubev
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Layers.Functional
public class PyMiscellaneousPsiOperationsTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testQualifiedNameExtraction() {
    checkAsQualifiedNameResult("foo.bar.baz", QualifiedName.fromDottedString("foo.bar.baz"));
    checkAsQualifiedNameResult("foo().bar.baz", null);
    checkAsQualifiedNameResult("foo.bar[0]", QualifiedName.fromDottedString("foo.bar.__getitem__"));
    checkAsQualifiedNameResult("foo[0].bar", null);
    checkAsQualifiedNameResult("foo[0][0]", null);
    checkAsQualifiedNameResult("-foo.bar", QualifiedName.fromDottedString("foo.bar.__neg__"));
    checkAsQualifiedNameResult("foo + bar", QualifiedName.fromDottedString("foo.__add__"));
    checkAsQualifiedNameResult("foo + bar + baz", null);
    checkAsQualifiedNameResult("foo.bar + baz", QualifiedName.fromDottedString("foo.bar.__add__"));
    checkAsQualifiedNameResult("-foo + bar", null);
  }

  @Test
  public void testAddingNameInFromImportStatement() {
    checkAddingNameInFromImport("from mod import foo", "bar", "foo", true, "from mod import bar, foo");
    checkAddingNameInFromImport("from mod import foo", "bar", "foo", false, "from mod import foo, bar");
    checkAddingNameInFromImport("from mod import foo", "bar", null, false, "from mod import bar, foo");
    checkAddingNameInFromImport("from mod import foo", "bar", null, true, "from mod import foo, bar");
    checkAddingNameInFromImport("from mod import (foo) # comment", "bar", "foo", true, "from mod import (bar, foo) # comment");
    checkAddingNameInFromImport("from mod import (foo) # comment", "bar", "foo", false, "from mod import (foo, bar) # comment");
    checkAddingNameInFromImport("from mod import (foo,)", "bar", "foo", false, "from mod import (foo, bar,)");
    checkAddingNameInFromImport("from mod import (foo # comment\n" +
                                "                )",
                                "bar", "foo", false,
                                "from mod import (foo, bar # comment\n" +
                                "                )");
    checkAddingNameInFromImport("from mod import ", "bar", null, false, "from mod import bar");
    checkAddingNameInFromImport("from mod import ", "bar", null, true, "from mod import bar");
    checkAddingNameInFromImport("from mod import (", "bar", null, true, "from mod import (bar");
    // TODO change where the placeholder empty import element is added in such cases
    //checkAddingNameInFromImport("from mod import ( # comment", "bar", null, true, "from mod import (bar # comment");
    checkAddingNameInFromImport("from mod import ()", "bar", null, true, "from mod import (bar)");
  }

  @Test
  public void testPrecedingImportBlock() {
    List<List<PsiComment>> blocks;
    blocks = getPrecedingImportBlocks("""
                                        # comment

                                        # comment
                                        # comment
                                        def func():\s
                                            pass""");
    assertEquals(2, blocks.size());
    assertEquals(1, blocks.get(0).size());
    assertEquals(2, blocks.get(1).size());

    blocks = getPrecedingImportBlocks("""
                                        # comment

                                        # comment
                                        # comment

                                        def func():\s
                                            pass""");
    assertEquals(3, blocks.size());
    assertEquals(1, blocks.get(0).size());
    assertEquals(2, blocks.get(1).size());
    assertEquals(0, blocks.get(2).size());

    blocks = getPrecedingImportBlocks("def func(): \n" +
                                      "    pass");
    assertEquals(0, blocks.size());

    blocks = getPrecedingImportBlocks("""
                                        # comment
                                        x = 42

                                        def func():\s
                                            pass""");
    assertEquals(0, blocks.size());

    blocks = getPrecedingImportBlocks("""
                                        # comment
                                        x = 42

                                        # comment
                                        def func():\s
                                            pass""");
    assertEquals(1, blocks.size());
    assertEquals(1, blocks.get(0).size());
  }

  private List<List<PsiComment>> getPrecedingImportBlocks(@NotNull String text) {
    PyFile file = assertInstanceOf(PyFile.class, py.get().getFixture().configureByText("a.py", text));
    PyFunction func = ReadAction.computeBlocking(() -> file.findTopLevelFunction("func"));
    return PyPsiUtils.getPrecedingCommentBlocks(func);
  }

  private void checkAddingNameInFromImport(@NotNull String fromImport,
                                           @NotNull String newName,
                                           @Nullable String anchorName,
                                           boolean before,
                                           @NotNull String result) {
    final PyElementGenerator generator = PyElementGenerator.getInstance(py.get().getFixture().getProject());
    final LanguageLevel languageLevel = LanguageLevel.PYTHON27;
    EdtTestUtil.runInEdtAndWait(() -> {
      final PyFromImportStatement fromImportElem = generator.createFromText(languageLevel, PyFromImportStatement.class, fromImport, new int[]{0});
      final PyImportElement anchor;
      if (anchorName != null) {
        anchor = ContainerUtil.find(fromImportElem.getImportElements(),
                                    importElem -> importElem.getImportedQName().toString().equals(anchorName));
        assertNotNull(anchor);
      }
      else {
        anchor = null;
      }
      final PyImportElement newNameElem = generator.createImportElement(languageLevel, newName, null);
      if (before) {
        fromImportElem.addBefore(newNameElem, anchor);
      }
      else {
        fromImportElem.addAfter(newNameElem, anchor);
      }
      assertEquals(result, fromImportElem.getText());
    });
  }

  private void checkAsQualifiedNameResult(@NotNull String expression, @Nullable QualifiedName expectedQualifiedName) {
    final PyElementGenerator generator = PyElementGenerator.getInstance(py.get().getFixture().getProject());
    final PyQualifiedExpression expr = ReadAction.computeBlocking(() -> (PyQualifiedExpression)generator.createExpressionFromText(LanguageLevel.PYTHON27, expression));
    ReadAction.runBlocking(() -> assertEquals(expectedQualifiedName, expr.asQualifiedName()));
  }

  @Test
  public void testNamedParameterIsPositionalOnly() {
    doTestParameterIsPositionalOnly(List.of(false, true, true, false, false), """
      class C:
          def func(__self, __a, __b, c, __d):
              pass
      """);
    doTestParameterIsPositionalOnly(List.of(true, true), """
      class C:
          @staticmethod
          def func(__self, __a):
              pass
      """);
    doTestParameterIsPositionalOnly(List.of(false, true), """
      class C:
          @classmethod
          def func(__self, __a):
              pass
      """);
    doTestParameterIsPositionalOnly(List.of(true, true), """
      def func(__self, __a):
          pass
      """);
    doTestParameterIsPositionalOnly(List.of(false, true, false, false), """
      class C:
          def func(self, __a, *__args, __b):
              pass
      """);
    doTestParameterIsPositionalOnly(List.of(false, true, false, false), """
      class C:
          def func(self, __a, *, __b):
              pass
      """);
    doTestParameterIsPositionalOnly(List.of(false, true, false), """
      class C:
          def func(self, __a, **__kwargs):
              pass
      """);
    doTestParameterIsPositionalOnly(List.of(false, true, false, false), """
      class C:
          def func(self, a, /, __b):
              pass
      """);
  }

  private void doTestParameterIsPositionalOnly(List<Boolean> expected, String testData) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText("a.py", testData);
    PyFunction func = ReadAction.computeBlocking(() -> myFixture.findElementByText("func", PyFunction.class));
    assertNotNull(func);
    List<Boolean> actual = ReadAction.computeBlocking(() -> ContainerUtil.map(func.getParameterList().getParameters(),
                                             p -> p instanceof PyNamedParameter np && np.isPositionalOnly()));
    assertIterableEquals(expected, actual);
  }
}
