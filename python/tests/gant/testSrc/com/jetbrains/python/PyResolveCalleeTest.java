// Copyright 2000-2017 JetBrains s.r.o.
// Use of this source code is governed by the Apache 2.0 license that can be
// found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiReference;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.ast.PyAstFunction;
import com.jetbrains.python.documentation.PythonDocumentationProvider;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.PyCallExpression;
import com.jetbrains.python.psi.impl.PyCallExpressionHelper;
import com.jetbrains.python.psi.resolve.PyResolveContext;
import com.jetbrains.python.psi.types.PyCallableType;
import com.jetbrains.python.psi.types.TypeEvalContext;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Layers.Functional
public class PyResolveCalleeTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @NotNull
  private PyCallableType resolveCallee() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final PsiReference ref = myFixture.getReferenceAtCaretPosition("/resolve/callee/" + py.get().getTestName(false) + ".py");
    final PyCallExpression call = PsiTreeUtil.getParentOfType(ref.getElement(), PyCallExpression.class);

    final TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
    final PyResolveContext resolveContext = PyResolveContext.defaultContext(context);

    final List<PyCallableType> callees = ReadAction.computeBlocking(() -> call.multiResolveCallee(resolveContext));
    assertEquals(1, callees.size());

    return callees.get(0);
  }

  @Test
  public void testInstanceCall() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final PyCallableType resolved = resolveCallee();
    assertNotNull(resolved.getCallable());

    ReadAction.runBlocking(() -> {
      final TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
      assertEquals("() -> None", PythonDocumentationProvider.getTypeName(resolved, context));
    });
  }

  @Test
  public void testClassCall() {
    final PyCallableType resolved = resolveCallee();
    assertNotNull(resolved.getCallable());
    ReadAction.runBlocking(() -> {
      assertEquals(null, resolved.getModifier());
    });
  }

  @Test
  public void testDecoCall() {
    final PyCallableType resolved = resolveCallee();
    assertNotNull(resolved.getCallable());
  }

  @Test
  public void testDecoParamCall() {
    final PyCallableType resolved = resolveCallee();
    assertNotNull(resolved.getCallable());
    ReadAction.runBlocking(() -> assertNull(resolved.getModifier()));
  }
  
  @Test
  public void testWrappedStaticMethod() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final PyCallableType resolved = resolveCallee();
    assertNotNull(resolved.getCallable());
    ReadAction.runBlocking(() -> {
      assertEquals(PyAstFunction.Modifier.STATICMETHOD, resolved.getModifier());

      final TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
      assertEquals("def foo(self: Unknown) -> None", PythonDocumentationProvider.getTypeName(resolved, context));
    });
  }
}
