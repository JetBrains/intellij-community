// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.util.QualifiedName;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.resolve.PyResolveUtil;
import com.jetbrains.python.psi.types.TypeEvalContext;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * A class body is a scope that does not inherit names: {@code class B(A): Y = X} raises
 * {@code NameError} even when {@code A.X} exists. Attribute access and name lookup are
 * different mechanisms.
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Layers.Functional
public class PyClassScopeNameResolveTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  // PY-94210
  @Test
  public void testClassBodyDoesNotSeeNameInheritedFromBase() {
    assertNotResolvedInClassScope("B", "X",
                                  """
                                    class A:
                                        X = 1

                                    class B(A):
                                        pass
                                    """);
  }

  // PY-94210
  @Test
  public void testClassBodyDoesNotSeeNameInheritedThroughTwoBases() {
    assertNotResolvedInClassScope("C", "X",
                                  """
                                    class A:
                                        X = 1

                                    class B(A):
                                        pass

                                    class C(B):
                                        pass
                                    """);
  }

  // PY-94210: `mro` comes from the metaclass `type`, not from `A`.
  @Test
  public void testClassBodyDoesNotSeeMetaclassMethod() {
    assertNotResolvedInClassScope("A", "mro",
                                  """
                                    class A:
                                        pass
                                    """);
  }

  @Test
  public void testClassBodySeesItsOwnName() {
    assertResolvedInClassScope("A", "X",
                               """
                                 class A:
                                     X = 1
                                 """);
  }

  @Test
  public void testClassBodySeesItsOwnMethod() {
    assertResolvedInClassScope("A", "m",
                               """
                                 class A:
                                     def m(self):
                                         pass
                                 """);
  }

  // Type parameters are the one inherited-looking name a class body does bind.
  @Test
  public void testClassBodySeesItsOwnTypeParameter() {
    assertResolvedInClassScope("G", "T",
                               """
                                 class G[T]:
                                     pass
                                 """);
  }

  private void assertNotResolvedInClassScope(@NotNull String className, @NotNull String name, @NotNull String text) {
    List<PsiElement> resolved = resolveInClassScope(className, name, text);
    assertThat(resolved).as("`" + name + "` must not resolve in the body of `" + className + "`").isEmpty();
  }

  private void assertResolvedInClassScope(@NotNull String className, @NotNull String name, @NotNull String text) {
    List<PsiElement> resolved = resolveInClassScope(className, name, text);
    assertFalse(resolved.isEmpty(), "`" + name + "` must resolve in the body of `" + className + "`");
  }

  private @NotNull List<PsiElement> resolveInClassScope(@NotNull String className,
                                                        @NotNull String name,
                                                        @NotNull String text) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    PyFile pyFile = (PyFile)myFixture.configureByText("a.py", text);
    PyClass pyClass = ReadAction.computeBlocking(() -> pyFile.findTopLevelClass(className));
    assertNotNull(pyClass, className);
    TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), pyFile);
    return ReadAction.computeBlocking(() -> PyResolveUtil.resolveQualifiedNameInScope(QualifiedName.fromDottedString(name), pyClass, context));
  }
}
