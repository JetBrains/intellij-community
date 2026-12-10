// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.intellij.idea.TestFor;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.RecursionManager;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiPolyVariantReference;
import com.intellij.psi.PsiReference;
import com.intellij.psi.ResolveResult;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.RegistryKey;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.codeInsight.dataflow.scope.ScopeUtil;
import com.jetbrains.python.codeInsight.typing.PyTypingTypeProvider;
import com.jetbrains.python.fixtures.PyResolveTestFixture;
import com.jetbrains.python.fixtures.PySingleFileResolveTestFixture;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyElement;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyNamedParameter;
import com.jetbrains.python.psi.PyParameter;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.psi.impl.PyBuiltinCache;
import com.jetbrains.python.psi.impl.PyNamedParameterImpl;
import com.jetbrains.python.psi.impl.PyPsiUtils;
import com.jetbrains.python.psi.types.PyClassType;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.TypeEvalContext;
import com.jetbrains.python.pyi.PyiUtil;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static com.jetbrains.python.fixtures.PyResolveTestFixture.assertIsBuiltin;
import static com.jetbrains.python.fixtures.PyResolveTestFixture.findReferenceByMarker;
import static com.jetbrains.python.fixtures.PyResolveTestFixtures.pyResolveFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Layers.Functional
public class Py3ResolveTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PySingleFileResolveTestFixture> resolve = pyResolveFixture(moduleFixture, this::doResolve);

  private PsiElement doResolve() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    myFixture.configureByFile("resolve/" + resolve.get().getTestName(false) + ".py");
    final PsiReference ref = PyResolveTestFixture.findReferenceByMarker(myFixture.getFile());
    return ReadAction.computeBlocking(ref::resolve);
  }

  @Test
  public void testObjectMethods() {  // PY-1494
    resolve.get().assertResolvesTo(PyFunction.class, PyNames.DUNDER_REPR);
  }

  // PY-5499
  @Test
  public void testTrueDiv() {
    resolve.get().assertResolvesTo(PyFunction.class, "__truediv__");
  }

  // PY-13734
  @Test
  public void testImplicitDunderClass() {
    assertIsBuiltin(resolve.get().assertResolvesTo(PyFunction.class, PyNames.__CLASS__));
  }

  @Test
  public void testImplicitDunderDoc() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, PyNames.DOC);
    assertIsBuiltin(expression);
  }

  @Test
  public void testImplicitDunderSizeOf() {
    resolve.get().assertUnresolved();
  }

  @Test
  public void testImplicitUndeclaredClassAttr() {
    resolve.get().assertUnresolved();
  }

  // PY-13734
  @Test
  public void testImplicitDunderClassWithClassAttr() {
    assertIsBuiltin(resolve.get().assertResolvesTo(PyFunction.class, PyNames.__CLASS__));
  }

  @Test
  public void testImplicitDunderDocWithClassAttr() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, PyNames.DOC);
    assertIsBuiltin(expression);
  }

  @Test
  public void testImplicitDunderSizeOfWithClassAttr() {
    resolve.get().assertUnresolved();
  }

  @Test
  public void testImplicitClassAttr() {
    resolve.get().assertUnresolved();
  }

  // PY-13734
  @Test
  public void testImplicitDunderClassWithInheritedClassAttr() {
    assertIsBuiltin(resolve.get().assertResolvesTo(PyFunction.class, PyNames.__CLASS__));
  }

  @Test
  public void testImplicitDunderDocWithInheritedClassAttr() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, PyNames.DOC);
    assertIsBuiltin(expression);
  }

  @Test
  public void testImplicitDunderSizeOfWithInheritedClassAttr() {
    resolve.get().assertUnresolved();
  }

  @Test
  public void testImplicitInheritedClassAttr() {
    resolve.get().assertUnresolved();
  }

  // PY-13734
  @Test
  public void testInstanceDunderClass() {
    assertIsBuiltin(resolve.get().assertResolvesTo(PyFunction.class, PyNames.__CLASS__));
  }

  @Test
  public void testInstanceDunderDoc() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, PyNames.DOC);
    assertIsBuiltin(expression);
  }

  @Test
  public void testInstanceDunderSizeOf() {
    final PyFunction expression = resolve.get().assertResolvesTo(PyFunction.class, PyNames.SIZEOF);
    assertIsBuiltin(expression);
  }

  @Test
  public void testInstanceUndeclaredClassAttr() {
    resolve.get().assertUnresolved();
  }

  // PY-13734
  @Test
  public void testInstanceDunderClassWithClassAttr() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, PyNames.__CLASS__);

    final PyClass cls = expression.getContainingClass();
    assertNotNull(cls);
    ReadAction.runBlocking(() -> assertEquals("A", cls.getName()));
  }

  @Test
  public void testInstanceDunderDocWithClassAttr() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, PyNames.DOC);

    final PyClass cls = expression.getContainingClass();
    assertNotNull(cls);
    ReadAction.runBlocking(() -> assertEquals("A", cls.getName()));
  }

  @Test
  public void testInstanceDunderSizeOfWithClassAttr() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, PyNames.SIZEOF);

    final PyClass cls = expression.getContainingClass();
    assertNotNull(cls);
    ReadAction.runBlocking(() -> assertEquals("A", cls.getName()));
  }

  @Test
  public void testInstanceClassAttr() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, "my_attr");

    final PyClass cls = expression.getContainingClass();
    assertNotNull(cls);
    ReadAction.runBlocking(() -> assertEquals("A", cls.getName()));
  }

  // PY-13734
  @Test
  public void testInstanceDunderClassWithInheritedClassAttr() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, PyNames.__CLASS__);

    final PyClass cls = expression.getContainingClass();
    assertNotNull(cls);
    ReadAction.runBlocking(() -> assertEquals("A", cls.getName()));
  }

  @Test
  public void testInstanceDunderDocWithInheritedClassAttr() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, PyNames.DOC);
    assertIsBuiltin(expression);
  }

  @Test
  public void testInstanceDunderSizeOfWithInheritedClassAttr() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, PyNames.SIZEOF);

    final PyClass cls = expression.getContainingClass();
    assertNotNull(cls);
    ReadAction.runBlocking(() -> assertEquals("A", cls.getName()));
  }

  @Test
  public void testInstanceInheritedClassAttr() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, "my_attr");

    final PyClass cls = expression.getContainingClass();
    assertNotNull(cls);
    ReadAction.runBlocking(() -> assertEquals("A", cls.getName()));
  }

  // PY-13734
  @Test
  public void testLocalDunderClass() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, PyNames.__CLASS__);

    final PyFunction function = PsiTreeUtil.getParentOfType(expression, PyFunction.class);
    assertNotNull(function);
    ReadAction.runBlocking(() -> assertEquals("foo", function.getName()));
  }

  // PY-13734
  @Test
  public void testTypeDunderClass() {
    assertIsBuiltin(resolve.get().assertResolvesTo(PyFunction.class, PyNames.__CLASS__));
  }

  @Test
  public void testTypeDunderDoc() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, PyNames.DOC);
    assertIsBuiltin(expression);
  }

  @Test
  public void testTypeDunderSizeOf() {
    final PyFunction expression = resolve.get().assertResolvesTo(PyFunction.class, PyNames.SIZEOF);
    assertIsBuiltin(expression);
  }

  @Test
  public void testTypeUndeclaredClassAttr() {
    resolve.get().assertUnresolved();
  }

  // PY-13734
  @Test
  public void testTypeDunderClassWithClassAttr() {
    assertIsBuiltin(resolve.get().assertResolvesTo(PyFunction.class, PyNames.__CLASS__));
  }

  @Test
  public void testTypeDunderDocWithClassAttr() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, PyNames.DOC);

    final PyClass cls = expression.getContainingClass();
    assertNotNull(cls);
    ReadAction.runBlocking(() -> assertEquals("A", cls.getName()));
  }

  @Test
  public void testTypeDunderSizeOfWithClassAttr() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, PyNames.SIZEOF);

    final PyClass cls = expression.getContainingClass();
    assertNotNull(cls);
    ReadAction.runBlocking(() -> assertEquals("A", cls.getName()));
  }

  @Test
  public void testTypeClassAttr() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, "my_attr");

    final PyClass cls = expression.getContainingClass();
    assertNotNull(cls);
    ReadAction.runBlocking(() -> assertEquals("A", cls.getName()));
  }

  // PY-13734
  @Test
  public void testTypeDunderClassWithInheritedClassAttr() {
    assertIsBuiltin(resolve.get().assertResolvesTo(PyFunction.class, PyNames.__CLASS__));
  }

  @Test
  public void testTypeDunderDocWithInheritedClassAttr() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, PyNames.DOC);
    assertIsBuiltin(expression);
  }

  @Test
  public void testTypeDunderSizeOfWithInheritedClassAttr() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, PyNames.SIZEOF);

    final PyClass cls = expression.getContainingClass();
    assertNotNull(cls);
    ReadAction.runBlocking(() -> assertEquals("A", cls.getName()));
  }

  @Test
  public void testTypeInheritedClassAttr() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, "my_attr");

    final PyClass cls = expression.getContainingClass();
    assertNotNull(cls);
    ReadAction.runBlocking(() -> assertEquals("A", cls.getName()));
  }

  // PY-13734
  @Test
  public void testDunderClassInDeclaration() {
    resolve.get().assertUnresolved();
  }

  @Test
  public void testDunderDocInDeclaration() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, PyNames.DOC);
    assertIsBuiltin(expression);
  }

  @Test
  public void testDunderSizeOfInDeclaration() {
    resolve.get().assertUnresolved();
  }

  @Test
  public void testUndeclaredClassAttrInDeclaration() {
    resolve.get().assertUnresolved();
  }

  // PY-13734
  @Test
  public void testDunderClassInDeclarationWithClassAttr() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, PyNames.__CLASS__);

    final PyClass cls = expression.getContainingClass();
    assertNotNull(cls);
    ReadAction.runBlocking(() -> assertEquals("A", cls.getName()));
  }

  @Test
  public void testDunderDocInDeclarationWithClassAttr() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, PyNames.DOC);

    final PyClass cls = expression.getContainingClass();
    assertNotNull(cls);
    ReadAction.runBlocking(() -> assertEquals("A", cls.getName()));
  }

  @Test
  public void testDunderSizeOfInDeclarationWithClassAttr() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, PyNames.SIZEOF);

    final PyClass cls = expression.getContainingClass();
    assertNotNull(cls);
    ReadAction.runBlocking(() -> assertEquals("A", cls.getName()));
  }

  @Test
  public void testClassAttrInDeclaration() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, "my_attr");

    final PyClass cls = expression.getContainingClass();
    assertNotNull(cls);
    ReadAction.runBlocking(() -> assertEquals("A", cls.getName()));
  }

  // PY-13734
  @Test
  public void testDunderClassInDeclarationWithInheritedClassAttr() {
    resolve.get().assertUnresolved();
  }

  @Test
  public void testDunderDocInDeclarationWithInheritedClassAttr() {
    final PyTargetExpression expression = resolve.get().assertResolvesTo(PyTargetExpression.class, PyNames.DOC);
    assertIsBuiltin(expression);
  }

  @Test
  public void testDunderSizeOfInDeclarationWithInheritedClassAttr() {
    resolve.get().assertUnresolved();
  }

  @Test
  public void testInheritedClassAttrInDeclaration() {
    resolve.get().assertUnresolved();
  }

  // PY-13734
  @Test
  public void testDunderClassInDeclarationInsideFunction() {
    resolve.get().assertUnresolved();
  }

  // PY-20864
  @Test
  public void testTopLevelVariableAnnotationFromTyping() {
    resolve.get().assertResolvesTo(PyElement.class, "List");
  }

  // PY-20864
  @Test
  public void testLocalVariableAnnotationWithInnerClass() {
    resolve.get().assertResolvesTo(PyClass.class, "MyType");
  }

  // PY-22971
  @Test
  public void testOverloadsAndNoImplementationInClass() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    // resolve to the first overload
    final PyFunction foo = resolve.get().assertResolvesTo(PyFunction.class, "foo");
    final TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());

    ReadAction.runBlocking(() -> {
      PyiUtil
        .getOverloads(foo, context)
        .forEach(
          overload -> {
            if (overload != foo) assertTrue(PyPsiUtils.isBefore(foo, overload));
          }
        );
    });
  }

  // PY-22971
  @Test
  public void testOverloadsAndImplementationInClass() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    // resolve to the implementation
    final PyFunction foo = resolve.get().assertResolvesTo(PyFunction.class, "foo");
    final TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
    ReadAction.runBlocking(() -> assertFalse(PyiUtil.isOverload(foo, context)));
  }

  // PY-22971
  @Test
  public void testOverloadsAndImplementationsInClass() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    // resolve to the first implementation
    final PyFunction foo = resolve.get().assertResolvesTo(PyFunction.class, "foo");
    final TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
    ReadAction.runBlocking(() -> assertFalse(PyiUtil.isOverload(foo, context)));

    final PyClass pyClass = foo.getContainingClass();
    assertNotNull(pyClass);

    ReadAction.runBlocking(() -> {
      pyClass.visitMethods(
        function -> {
          assertTrue(PyiUtil.isOverload(function, context) || function == foo || PyPsiUtils.isBefore(foo, function));
          return true;
        },
        false,
        context
      );
    });
  }

  // PY-22971
  @Test
  public void testTopLevelOverloadsAndNoImplementation() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    // resolve to the first overload
    final PyFunction foo = resolve.get().assertResolvesTo(PyFunction.class, "foo");
    final TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
    ReadAction.runBlocking(() -> {
      assertTrue(PyiUtil.isOverload(foo, context));

      PyiUtil
        .getOverloads(foo, context)
        .forEach(
          overload -> {
            if (overload != foo) assertTrue(PyPsiUtils.isBefore(foo, overload));
          }
        );
    });
  }

  // PY-22971
  @Test
  public void testTopLevelOverloadsAndImplementation() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    // resolve to the implementation
    final PyFunction foo = resolve.get().assertResolvesTo(PyFunction.class, "foo");
    final TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
    ReadAction.runBlocking(() -> assertFalse(PyiUtil.isOverload(foo, context)));
  }

  // PY-22971
  @Test
  public void testTopLevelOverloadsAndImplementations() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    // resolve to the first overload because there is no subsequent implementation before the reference
    final PyFunction foo = resolve.get().assertResolvesTo(PyFunction.class, "foo");
    final TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
    ReadAction.runBlocking(() -> {
      assertTrue(PyiUtil.isOverload(foo, context));

      ((PyFile)foo.getContainingFile())
        .getTopLevelFunctions()
        .forEach(
          function -> assertTrue(function == foo || PyPsiUtils.isBefore(foo, function))
        );
    });
  }

  // PY-22971
  @Test
  public void testOverloadsAndNoImplementationInImportedClass() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    // resolve to the first overload
    myFixture
      .copyDirectoryToProject("resolve/OverloadsAndNoImplementationInImportedClassDep", "OverloadsAndNoImplementationInImportedClassDep");
    final PyFunction foo = resolve.get().assertResolvesTo(PyFunction.class, "foo");
    final TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());

    ReadAction.runBlocking(() -> PyiUtil
      .getOverloads(foo, context)
      .forEach(
        overload -> {
          if (overload != foo) assertTrue(PyPsiUtils.isBefore(foo, overload));
        }
      ));
  }

  // PY-22971
  @Test
  public void testOverloadsAndImplementationInImportedClass() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    // resolve to the implementation
    myFixture
      .copyDirectoryToProject("resolve/OverloadsAndImplementationInImportedClassDep", "OverloadsAndImplementationInImportedClassDep");
    final PyFunction foo = resolve.get().assertResolvesTo(PyFunction.class, "foo");
    final TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
    assertFalse(PyiUtil.isOverload(foo, context));
  }

  // PY-22971
  @Test
  public void testOverloadsAndImplementationsInImportedClass() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    // resolve to the first implementation
    myFixture
      .copyDirectoryToProject("resolve/OverloadsAndImplementationsInImportedClassDep", "OverloadsAndImplementationsInImportedClassDep");
    final PyFunction foo = resolve.get().assertResolvesTo(PyFunction.class, "foo");
    final TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
    assertFalse(PyiUtil.isOverload(foo, context));

    final PyClass pyClass = foo.getContainingClass();
    assertNotNull(pyClass);

    ReadAction.runBlocking(() -> pyClass.visitMethods(
      function -> {
        assertTrue(PyiUtil.isOverload(function, context) || function == foo || PyPsiUtils.isBefore(foo, function));
        return true;
      },
      false,
      context
    ));
  }

  // PY-22971
  @Test
  public void testOverloadsAndNoImplementationInImportedModule() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    // resolve to the first overload
    myFixture
      .copyDirectoryToProject("resolve/OverloadsAndNoImplementationInImportedModuleDep", "OverloadsAndNoImplementationInImportedModuleDep");
    final PyFunction foo = resolve.get().assertResolvesTo(PyFunction.class, "foo");
    final TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());

    ReadAction.runBlocking(() -> PyiUtil
      .getOverloads(foo, context)
      .forEach(
        overload -> {
          if (overload != foo) assertTrue(PyPsiUtils.isBefore(foo, overload));
        }
      ));
  }

  // PY-22971
  @Test
  public void testOverloadsAndImplementationInImportedModule() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    // resolve to the implementation
    myFixture
      .copyDirectoryToProject("resolve/OverloadsAndImplementationInImportedModuleDep", "OverloadsAndImplementationInImportedModuleDep");
    final PyFunction foo = resolve.get().assertResolvesTo(PyFunction.class, "foo");
    final TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
    assertFalse(PyiUtil.isOverload(foo, context));
  }

  // PY-22971
  @Test
  public void testOverloadsAndImplementationsInImportedModule() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    // resolve to the last implementation
    myFixture
      .copyDirectoryToProject("resolve/OverloadsAndImplementationsInImportedModuleDep", "OverloadsAndImplementationsInImportedModuleDep");
    final PyFunction foo = resolve.get().assertResolvesTo(PyFunction.class, "foo");
    final TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
    assertFalse(PyiUtil.isOverload(foo, context));

    ReadAction.runBlocking(() -> {
      ((PyFile)foo.getContainingFile())
        .getTopLevelFunctions()
        .forEach(
          function -> assertTrue(PyiUtil.isOverload(function, context) || function == foo || PyPsiUtils.isBefore(function, foo))
        );
    });
  }

  // PY-30512
  @Test
  public void testDunderBuiltins() {
    final PsiElement element = doResolve();
    assertEquals(PyBuiltinCache.getInstance(resolve.get().getFixture().getFile()).getBuiltinsFile(), element);
  }

  // PY-20783
  @Test
  public void testFStringFunctionParameter() {
    resolve.get().assertResolvesTo(PyParameter.class, "param");
  }

  // PY-20783
  @Test
  public void testFStringLocalVariable() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
  }

  // PY-20783
  @Test
  public void testFStringLocalVariableUnresolved() {
    assertNull(doResolve());
  }

  // PY-20783
  @Test
  public void testFStringNestedScopes() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
  }

  // PY-21479
  @Test
  public void testFStringComprehensionTarget() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
  }

  // PY-21479
  @Test
  public void testFStringComprehensionSourcePart() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
  }

  // PY-21479
  @Test
  public void testFStringNestedInResultComprehensionSourcePart() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
  }

  // PY-21479
  @Test
  public void testFStringComprehensionConditionPart() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
  }

  // PY-21479
  @Test
  public void testFStringNestedComprehensionSourcePart() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
  }

  // PY-22094
  @Test
  public void testFStringInsideAssertStatement() {
    resolve.get().assertResolvesTo(PyParameter.class, "name");
  }

  // PY-21493
  @Test
  public void testRegexpAndFStringCombined() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
  }

  // PY-29898
  @Test
  public void testKeywordArgumentToDataclassAttribute() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "some_attr");
  }

  // PY-29898
  @Test
  public void testKeywordArgumentToAttrsAttribute() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "some_attr");
  }

  // PY-55231
  @Test
  public void testKeywordArgumentToConstructorParameter() {
    resolve.get().assertResolvesTo(PyNamedParameterImpl.class, "param");
  }

  // PY-30942
  @Test
  public void testUserPyiInsteadUserPy() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    myFixture.copyDirectoryToProject("resolve/" + resolve.get().getTestName(false), "");
    myFixture.configureByFile("main.py");

    final PsiElement element = ReadAction.computeBlocking(() -> PyResolveTestFixture.findReferenceByMarker(myFixture.getFile()).resolve());
    assertInstanceOf(PyFunction.class, element);
    assertEquals("foo.pyi", element.getContainingFile().getName());
  }

  // PY-30942
  @Test
  public void testUserPyInsteadProvidedPyi() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/" + resolve.get().getTestName(false);
    myFixture.copyDirectoryToProject(path + "/pkg", "pkg");
    myFixture.configureByFile(path + "/main.py");

    resolve.get().runWithAdditionalClassEntryInSdkRoots(
      path + "/lib",
      () -> {
        final PsiElement element = ReadAction.computeBlocking(() -> PyResolveTestFixture.findReferenceByMarker(myFixture.getFile()).resolve());
        assertInstanceOf(PyFunction.class, element);

        final PsiFile file = element.getContainingFile();
        assertEquals("foo.py", file.getName());
        assertEquals("src", ReadAction.computeBlocking(() -> file.getParent().getParent().getName()));
      }
    );
  }

  // PY-32963, PY-86147
  @Test
  public void testStubPackageInsteadProvidedPyi() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/" + resolve.get().getTestName(false);
    myFixture.configureByFile(path + "/main.py");

    resolve.get().runWithAdditionalClassEntryInSdkRoots(
      path + "/lib",
      () -> {
        final PsiElement element = ReadAction.computeBlocking(() -> PyResolveTestFixture.findReferenceByMarker(myFixture.getFile()).resolve());

        final PsiFile file = element.getContainingFile();
        assertEquals("foo.pyi", file.getName());
        assertEquals("pkg-stubs", ReadAction.computeBlocking(() -> file.getParent().getName()));
      }
    );
  }

  // PY-30942
  @Test
  public void testStubPackageInsteadInlinePackage() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/" + resolve.get().getTestName(false);
    myFixture.configureByFile(path + "/main.py");

    resolve.get().runWithAdditionalClassEntryInSdkRoots(
      path + "/lib",
      () -> {
        final PsiElement element = ReadAction.computeBlocking(() -> PyResolveTestFixture.findReferenceByMarker(myFixture.getFile()).resolve());

        final PsiFile file = element.getContainingFile();
        assertEquals("foo.pyi", file.getName());
        assertEquals("pkg-stubs", ReadAction.computeBlocking(() -> file.getParent().getName()));
      }
    );
  }

  // PY-30942
  @Test
  public void testStubPackageInsteadInlinePackageFullyQName() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/" + resolve.get().getTestName(false);
    myFixture.configureByFile(path + "/main.py");

    resolve.get().runWithAdditionalClassEntryInSdkRoots(
      path + "/lib",
      () -> {
        final PsiElement element = ReadAction.computeBlocking(() -> PyResolveTestFixture.findReferenceByMarker(myFixture.getFile()).resolve());
        assertInstanceOf(PyFunction.class, element);

        final PsiFile file = element.getContainingFile();
        assertEquals("foo.pyi", file.getName());
        assertEquals("pkg-stubs", ReadAction.computeBlocking(() -> file.getParent().getName()));
      }
    );
  }

  // PY-30942
  @Test
  public void testInlinePackageInsteadTypeShed() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/" + resolve.get().getTestName(false);
    myFixture.configureByFile(path + "/main.py");

    resolve.get().runWithAdditionalClassEntryInSdkRoots(
      path + "/lib",
      () -> {
        final PsiElement element = ReadAction.computeBlocking(() -> PyResolveTestFixture.findReferenceByMarker(myFixture.getFile()).resolve());
        assertInstanceOf(PyFunction.class, element);
        assertEquals("process.py", element.getContainingFile().getName());
      }
    );
  }

  // PY-30942
  @Test
  public void testTypeShedInsteadPy() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "MINYEAR", "datetime.pyi");
  }

  // PY-30942
  @Test
  public void testInlinePackageInsteadPartialStubPackage() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/" + resolve.get().getTestName(false);
    myFixture.configureByFile(path + "/main.py");

    resolve.get().runWithAdditionalClassEntryInSdkRoots(
      path + "/lib",
      () -> {
        final PsiElement element = ReadAction.computeBlocking(() -> PyResolveTestFixture.findReferenceByMarker(myFixture.getFile()).resolve());
        assertInstanceOf(PyFunction.class, element);
        assertEquals("foo.py", element.getContainingFile().getName());
      }
    );
  }

  // PY-32286
  @Test
  public void testPartialStubPackageInsteadInlinePackage() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/" + resolve.get().getTestName(false);
    myFixture.configureByFile(path + "/main.py");

    resolve.get().runWithAdditionalClassEntryInSdkRoots(
      path + "/lib",
      () -> {
        final PsiReference reference = PyResolveTestFixture.findReferenceByMarker(myFixture.getFile());
        assertInstanceOf(PsiPolyVariantReference.class, reference);

        final ResolveResult[] results = ReadAction.computeBlocking(() -> ((PsiPolyVariantReference)reference).multiResolve(false));
        assertEquals(1, results.length);

        final PsiElement element = results[0].getElement();
        assertInstanceOf(PyFunction.class, element);
        assertEquals("foo.pyi", element.getContainingFile().getName());
      }
    );
  }

  // PY-55589
  @Test
  public void testPyInsteadPartialStubPackageAnotherImport() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/" + resolve.get().getTestName(false);
    myFixture.configureByFile(path + "/main.py");

    resolve.get().runWithAdditionalClassEntryInSdkRoots(
      path + "/lib",
      () -> {
        final PsiElement element = ReadAction.computeBlocking(() -> PyResolveTestFixture.findReferenceByMarker(myFixture.getFile()).resolve());
        assertInstanceOf(PyFunction.class, element);
        assertEquals("foo.py", element.getContainingFile().getName());
      }
    );
  }

  // PY-55589
  @Test
  public void testNoRuntimeMembersInsteadPartialStubPackageModule() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/" + resolve.get().getTestName(false);
    myFixture.configureByFile(path + "/main.py");

    resolve.get().runWithAdditionalClassEntryInSdkRoots(
      path + "/lib",
      () -> assertNull(ReadAction.computeBlocking(PyResolveTestFixture.findReferenceByMarker(myFixture.getFile())::resolve))
    );
  }

  // PY-30942
  @Test
  public void testNoInlinePackageInsteadStubPackage() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/" + resolve.get().getTestName(false);
    myFixture.configureByFile(path + "/main.py");

    resolve.get().runWithAdditionalClassEntryInSdkRoots(
      path + "/lib",
      () -> assertNull(ReadAction.computeBlocking(PyResolveTestFixture.findReferenceByMarker(myFixture.getFile())::resolve))
    );
  }

  // PY-30942
  @Test
  public void testNoInlinePackageInsteadStubPackageAnotherImport() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/" + resolve.get().getTestName(false);
    myFixture.configureByFile(path + "/main.py");

    resolve.get().runWithAdditionalClassEntryInSdkRoots(
      path + "/lib",
      () -> assertNull(ReadAction.computeBlocking(PyResolveTestFixture.findReferenceByMarker(myFixture.getFile())::resolve))
    );
  }

  // PY-55589
  @Test
  public void testNoPyInsteadNonPartialStubPackageMarker() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/" + resolve.get().getTestName(false);
    myFixture.configureByFile(path + "/main.py");

    resolve.get().runWithAdditionalClassEntryInSdkRoots(
      path + "/lib",
      () -> assertNull(ReadAction.computeBlocking(PyResolveTestFixture.findReferenceByMarker(myFixture.getFile())::resolve))
    );
  }

  // PY-55589
  @Test
  public void testPyInsteadNamespaceStubPackage() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/" + resolve.get().getTestName(false);
    myFixture.configureByFile(path + "/main.py");

    resolve.get().runWithAdditionalClassEntryInSdkRoots(
      path + "/lib",
      () -> {
        final PsiElement element = ReadAction.computeBlocking(() -> PyResolveTestFixture.findReferenceByMarker(myFixture.getFile()).resolve());
        assertInstanceOf(PyFunction.class, element);
        assertEquals("foo.py", element.getContainingFile().getName());
      }
    );
  }

  // PY-55589
  @Test
  public void testPyInsteadPartialUserStubPackage() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/" + resolve.get().getTestName(false);
    myFixture.copyDirectoryToProject(path + "/project", "");
    myFixture.configureByFile("main.py");

    resolve.get().runWithAdditionalClassEntryInSdkRoots(
      path + "/lib",
      () -> {
        final PsiElement element = ReadAction.computeBlocking(() -> PyResolveTestFixture.findReferenceByMarker(myFixture.getFile()).resolve());
        assertInstanceOf(PyFunction.class, element);
        assertEquals("foo.py", element.getContainingFile().getName());
      }
    );
  }

  // PY-55589
  @Test
  public void testPyInsteadPartialUserStubPackageSourceRoot() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/" + resolve.get().getTestName(false);
    myFixture.copyDirectoryToProject(path, "");
    myFixture.configureByFile("main.py");

    final Module module = myFixture.getModule();
    final VirtualFile sourceRoot = myFixture.findFileInTempDir("stubs");
    assertNotNull(sourceRoot);

    PsiTestUtil.addSourceRoot(module, sourceRoot);
    try {
      final PsiElement element = ReadAction.computeBlocking(() -> PyResolveTestFixture.findReferenceByMarker(myFixture.getFile()).resolve());
      assertInstanceOf(PyFunction.class, element);
      assertEquals("mymodule.py", element.getContainingFile().getName());
    }
    finally {
      PsiTestUtil.removeSourceRoot(module, sourceRoot);
    }
  }

  // PY-55589
  @Test
  public void testPyInsteadNestedPartialUserStubPackage() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/" + resolve.get().getTestName(false);
    myFixture.copyDirectoryToProject(path, "");
    myFixture.configureByFile("main.py");

    final Module module = myFixture.getModule();
    final VirtualFile sourceRoot = myFixture.findFileInTempDir("stubs");
    assertNotNull(sourceRoot);

    PsiTestUtil.addSourceRoot(module, sourceRoot);
    try {
      final PsiElement element = ReadAction.computeBlocking(() -> PyResolveTestFixture.findReferenceByMarker(myFixture.getFile()).resolve());
      assertInstanceOf(PyFunction.class, element);
      assertEquals("mymodule.py", element.getContainingFile().getName());
    }
    finally {
      PsiTestUtil.removeSourceRoot(module, sourceRoot);
    }
  }

  // PY-55589
  @Test
  public void testEditingPyTypedInvalidatesPartialUserStubPackageResolveCache() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/PyInsteadPartialUserStubPackage";
    myFixture.copyDirectoryToProject(path + "/project", "");
    myFixture.configureByFile("main.py");

    resolve.get().runWithAdditionalClassEntryInSdkRoots(
      path + "/lib",
      () -> {
        final PsiElement initial = ReadAction.computeBlocking(() -> PyResolveTestFixture.findReferenceByMarker(myFixture.getFile()).resolve());
        assertInstanceOf(PyFunction.class, initial);
        assertEquals("foo.py", initial.getContainingFile().getName());

        final VirtualFile pyTyped = myFixture.findFileInTempDir("pkg/py.typed");
        assertNotNull(pyTyped);

        WriteAction.run(() -> {
          try {
            VfsUtil.saveText(pyTyped, "");
          }
          catch (IOException e) {
            throw new RuntimeException(e);
          }
        });
        EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.waitForAlarm(300));

        assertNull(ReadAction.computeBlocking(PyResolveTestFixture.findReferenceByMarker(myFixture.getFile())::resolve));
      }
    );
  }

  // PY-55589
  @Test
  public void testEditingUnsavedPyTypedInvalidatesPartialUserStubPackageResolveCache() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/PyInsteadPartialUserStubPackage";
    myFixture.copyDirectoryToProject(path + "/project", "");
    myFixture.configureByFile("main.py");

    resolve.get().runWithAdditionalClassEntryInSdkRoots(
      path + "/lib",
      () -> {
        final PsiElement initial = ReadAction.computeBlocking(() -> PyResolveTestFixture.findReferenceByMarker(myFixture.getFile()).resolve());
        assertInstanceOf(PyFunction.class, initial);
        assertEquals("foo.py", initial.getContainingFile().getName());

        final VirtualFile pyTyped = myFixture.findFileInTempDir("pkg/py.typed");
        assertNotNull(pyTyped);

        final Document pyTypedDocument = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(pyTyped));
        assertNotNull(pyTypedDocument);

        EdtTestUtil.runInEdtAndWait(() -> WriteAction.run(() -> pyTypedDocument.setText("")));
        assertTrue(FileDocumentManager.getInstance().isDocumentUnsaved(pyTypedDocument));
        EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.waitForAlarm(300));

        assertNull(ReadAction.computeBlocking(PyResolveTestFixture.findReferenceByMarker(myFixture.getFile())::resolve));
      }
    );
  }

  // PY-55589
  @Test
  public void testNoPyInsteadCompleteUserStubPackage() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/" + resolve.get().getTestName(false);
    myFixture.copyDirectoryToProject(path + "/project", "");
    myFixture.configureByFile("main.py");

    resolve.get().runWithAdditionalClassEntryInSdkRoots(
      path + "/lib",
      () -> assertNull(ReadAction.computeBlocking(PyResolveTestFixture.findReferenceByMarker(myFixture.getFile())::resolve))
    );
  }

  // PY-65967
  @Test
  public void testPyInsteadPartialTypeShed() throws IOException {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/" + resolve.get().getTestName(false);
    myFixture.configureByFile(path + "/main.py");
    resolve.get().enableTestDataTypeshedStubsForPackages("pycharm-test-partial-typeshed");

    resolve.get().runWithAdditionalClassEntryInSdkRoots(
      path + "/lib",
      () -> {
        final PsiElement element = ReadAction.computeBlocking(() -> PyResolveTestFixture.findReferenceByMarker(myFixture.getFile()).resolve());
        assertInstanceOf(PyFunction.class, element);
        assertEquals("shortcuts.py", element.getContainingFile().getName());
      }
    );
  }

  // A partial stub package hides the runtime module that it has a stub for
  @TestFor(issues = "PY-92668")
  @Test
  public void testNoRuntimeModuleBesidePartialTypeShedModule() throws IOException {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/" + resolve.get().getTestName(false);
    myFixture.configureByFile(path + "/main.py");
    resolve.get().enableTestDataTypeshedStubsForPackages("pycharm-test-partial-typeshed");

    resolve.get().runWithAdditionalClassEntryInSdkRoots(
      path + "/lib",
      () -> assertNull(ReadAction.computeBlocking(PyResolveTestFixture.findReferenceByMarker(myFixture.getFile())::resolve))
    );
  }

  // PY-65967
  @Test
  public void testNoPyInsteadCompleteTypeShed() throws IOException {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/" + resolve.get().getTestName(false);
    myFixture.configureByFile(path + "/main.py");
    resolve.get().enableTestDataTypeshedStubsForPackages("pycharm-test-complete-typeshed");

    resolve.get().runWithAdditionalClassEntryInSdkRoots(
      path + "/lib",
      () -> assertNull(ReadAction.computeBlocking(PyResolveTestFixture.findReferenceByMarker(myFixture.getFile())::resolve))
    );
  }

  // PY-65967
  @Test
  public void testNoPyInsteadFalsePartialTypeShed() throws IOException {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/" + resolve.get().getTestName(false);
    myFixture.configureByFile(path + "/main.py");
    resolve.get().enableTestDataTypeshedStubsForPackages("pycharm-test-false-partial-typeshed");

    resolve.get().runWithAdditionalClassEntryInSdkRoots(
      path + "/lib",
      () -> assertNull(ReadAction.computeBlocking(PyResolveTestFixture.findReferenceByMarker(myFixture.getFile())::resolve))
    );
  }

  // The bundled typeshed stubs of peewee cover only a part of `playhouse` and mark it with `partial-stub = true`
  @TestFor(issues = "PY-92668")
  @Test
  public void testPyInsteadPartialTypeShedOfPeewee() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/" + resolve.get().getTestName(false);
    myFixture.configureByFile(path + "/main.py");
    resolve.get().enablePyiStubsForPackages("peewee");

    resolve.get().runWithAdditionalClassEntryInSdkRoots(
      path + "/lib",
      () -> {
        final PsiElement element = ReadAction.computeBlocking(() -> PyResolveTestFixture.findReferenceByMarker(myFixture.getFile()).resolve());
        assertInstanceOf(PyFunction.class, element);
        assertEquals("shortcuts.py", element.getContainingFile().getName());
      }
    );
  }

  // PY-31354
  @Test
  public void testStubPackageInOtherRoot() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    final String path = "resolve/" + resolve.get().getTestName(false);
    myFixture.configureByFile(path + "/main.py");

    resolve.get().runWithAdditionalClassEntryInSdkRoots(
      path + "/lib1",
      () ->
        resolve.get().runWithAdditionalClassEntryInSdkRoots(
          path + "/lib2",
          () -> {
            final PsiElement element = ReadAction.computeBlocking(() -> PyResolveTestFixture.findReferenceByMarker(myFixture.getFile()).resolve());
            assertInstanceOf(PyFunction.class, element);
            assertEquals("foo.pyi", element.getContainingFile().getName());
          }
        )
    );
  }

  // PY-25832
  @Test
  public void testTypeVarBoundAttribute() {
    resolve.get().assertResolvesTo(PyFunction.class, "upper", "builtins.pyi");
  }

  // PY-25832
  @Test
  public void testTypeVarConstraintAttribute() {
    resolve.get().assertResolvesTo(PyFunction.class, "bit_length", "builtins.pyi");
  }

  // PY-25832
  @Test
  public void testTypeVarClassObjectBoundAttribute() {
    assertNull(doResolve());
  }

  // PY-36158
  @Test
  public void testDataclassFieldsDataclassesStarImport() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
  }

  @Test
  public void testInstanceAttrAbove() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
  }

  @Test
  public void testNoResolveInstanceAttrBelow() {
    resolve.get().assertUnresolved();
  }

  @Test
  public void testNoResolveInstanceAttrSameLine() {
    resolve.get().assertUnresolved();
  }

  @Test
  public void testInstanceAttrOtherMethod() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
  }

  @Test
  public void testInstanceAttrOtherMethodAndAbove() {
    final PyTargetExpression target = resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
    final PyFunction function = ReadAction.computeBlocking(() -> assertInstanceOf(PyFunction.class, ScopeUtil.getScopeOwner(target)));
    ReadAction.runBlocking(() -> assertEquals("g", function.getName()));
  }

  @Test
  public void testInstanceAttrBelowAndOtherMethodAbove() {
    final PyTargetExpression target = resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
    final PyFunction function = ReadAction.computeBlocking(() -> assertInstanceOf(PyFunction.class, ScopeUtil.getScopeOwner(target)));
    ReadAction.runBlocking(() -> assertEquals("g", function.getName()));
  }

  @Test
  public void testInstanceAttrBelowAndOtherMethodBelow() {
    final PyTargetExpression target = resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
    final PyFunction function = ReadAction.computeBlocking(() -> assertInstanceOf(PyFunction.class, ScopeUtil.getScopeOwner(target)));
    ReadAction.runBlocking(() -> assertEquals("g", function.getName()));
  }

  @Test
  public void testInstanceAttrInheritedAndAbove() {
    final PyTargetExpression target = resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
    final PyFunction function = ReadAction.computeBlocking(() -> assertInstanceOf(PyFunction.class, ScopeUtil.getScopeOwner(target)));
    ReadAction.runBlocking(() -> assertEquals("f", function.getName()));
  }

  @Test
  public void testInstanceAttrInheritedAndBelow() {
    final PyTargetExpression target = resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
    final PyFunction function = ReadAction.computeBlocking(() -> assertInstanceOf(PyFunction.class, ScopeUtil.getScopeOwner(target)));
    ReadAction.runBlocking(() -> assertEquals("g", function.getName()));
  }

  @Test
  public void testInstanceAttrBelowEarlierByControlFlow() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
  }

  @Test
  public void testInstanceAttrBelowDifferentBranchesOfSameIfStatement() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
  }

  @Test
  public void testInstanceAttrBothEarlierAndLater() {
    PyTargetExpression target = resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
    ReadAction.runBlocking(() -> assertEquals("self.foo = 1", target.getParent().getText()));
  }

  @Test
  public void testInstanceAttrBelowInInitAndOtherMethodAbove() {
    final PyTargetExpression target = resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
    final PyFunction function = ReadAction.computeBlocking(() -> assertInstanceOf(PyFunction.class, ScopeUtil.getScopeOwner(target)));
    ReadAction.runBlocking(() -> assertEquals("g", function.getName()));
  }

  // PY-48012
  @Test
  public void testKeywordPatternResolvesToInstanceAttribute() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
  }

  // PY-48012
  @Test
  public void testKeywordPatternResolvesToClassAttribute() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
  }

  // PY-48012
  @Test
  public void testKeywordPatternResolvesToProperty() {
    resolve.get().assertResolvesTo(PyFunction.class, "foo");
  }

  // PY-48012
  @Test
  public void testKeywordPatternResolvesToInheritedInstanceAttribute() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
  }

  // PY-48012
  @Test
  public void testKeywordPatternResolvesToInheritedClassAttribute() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
  }

  // PY-48012
  @Test
  public void testKeywordPatternResolvesToInheritedProperty() {
    resolve.get().assertResolvesTo(PyFunction.class, "foo");
  }

  // PY-82115
  @Test
  public void testNonlocalInPresenceOfGlobalInNestedFunction() {
    PyTargetExpression target = resolve.get().assertResolvesTo(PyTargetExpression.class, "s");
    PyFunction function = ReadAction.computeBlocking(() -> assertInstanceOf(PyFunction.class, ScopeUtil.getScopeOwner(target)));
    ReadAction.runBlocking(() -> assertEquals("outer1", function.getName()));
  }

  // PY-82115
  @Test
  public void testNonlocalInPresenceOfGlobalInOuterScope() {
    assertResolvesToItself();
  }

  // PY-82115
  @Test
  public void testNonlocalNotResolvedToGlobalName() {
    assertResolvesToItself();
  }

  // PY-82699
  @Test
  public void testTypeParameterRebindToLocalVariableInEnclosingScope() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "T");
  }

  // PY-82699
  @Test
  public void testTypeParameterRebindToLocalVariableInSameScope() {
    resolve.get().assertUnresolved();
  }

  // PY-82850, PY-83181
  @Test
  @RegistryKey(key = "python.use.better.control.flow.type.inference", value = "true")
  public void testNonIdempotentComputation() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    RecursionManager.assertOnRecursionPrevention(resolve.get().getTestRootDisposable());

    myFixture.configureByFile("resolve/" + resolve.get().getTestName(false) + ".py");
    PsiElement result1 = ReadAction.computeBlocking(() -> findReferenceByMarker(myFixture.getFile(), "<ref1>").resolve());
    assertNotNull(result1);

    PsiElement result2 = ReadAction.computeBlocking(() -> findReferenceByMarker(myFixture.getFile(), "<ref2>").resolve());
    assertNotNull(result2);
  }

  // PY-83803
  @Test
  @RegistryKey(key = "python.use.better.control.flow.type.inference", value = "true")
  public void testNonIdempotentComputation2() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    RecursionManager.assertOnRecursionPrevention(resolve.get().getTestRootDisposable());

    myFixture.configureByFile("resolve/" + resolve.get().getTestName(false) + ".py");
    PsiElement result1 = ReadAction.computeBlocking(() -> findReferenceByMarker(myFixture.getFile(), "<ref1>").resolve());
    assertNotNull(result1);

    PsiElement result2 = ReadAction.computeBlocking(() -> findReferenceByMarker(myFixture.getFile(), "<ref2>").resolve());
    assertNotNull(result2);
  }


  // PY-83181
  @Test
  public void testParameterAnnotationSelfShadow() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    myFixture.configureByFile("resolve/" + resolve.get().getTestName(false) + ".py");
    PyFunction function = PsiTreeUtil.findChildOfType(myFixture.getFile(), PyFunction.class);
    assertNotNull(function);
    PyNamedParameter parameter = ReadAction.computeBlocking(() -> function.getParameterList().getParameters()[0].getAsNamed());
    assertNotNull(parameter);

    // Force the stub-only resolution path, the one used when evaluating an annotations without switching to AST.
    TypeEvalContext fallbackContext = TypeEvalContext.codeInsightFallback(myFixture.getProject());
    PyExpression annotationExpr = ReadAction.computeBlocking(() -> PyTypingTypeProvider.getAnnotationValue(parameter, fallbackContext));
    assertNotNull(annotationExpr, "annotation fragment");

    Ref<PyType> typeRef = ReadAction.computeBlocking(() -> PyTypingTypeProvider.getType(annotationExpr, fallbackContext));
    assertNotNull(typeRef, "resolved type");
    PyType type = typeRef.get();
    assertInstanceOf(PyClassType.class, type);
    assertEquals("builtins.object", ((PyClassType)type).getClassQName());
  }

  // PY-83181
  @Test
  public void testReturnAnnotationSelfShadow() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    myFixture.configureByFile("resolve/" + resolve.get().getTestName(false) + ".py");
    PyFunction function = PsiTreeUtil.findChildOfType(myFixture.getFile(), PyFunction.class);
    assertNotNull(function);

    // Force the stub-only resolution path, the one used when evaluating an annotations without switching to AST.
    TypeEvalContext fallbackContext = TypeEvalContext.codeInsightFallback(myFixture.getProject());
    PyExpression returnAnnotationExpr = ReadAction.computeBlocking(() -> PyTypingTypeProvider.getAnnotationValue(function, fallbackContext));
    assertNotNull(returnAnnotationExpr, "annotation fragment");

    Ref<PyType> typeRef = ReadAction.computeBlocking(() -> PyTypingTypeProvider.getType(returnAnnotationExpr, fallbackContext));
    assertNotNull(typeRef, "resolved type");
    PyType type = typeRef.get();
    assertInstanceOf(PyClassType.class, type);
    assertEquals("builtins.object", ((PyClassType)type).getClassQName());
  }

  private void assertResolvesToItself() {
    PsiElement resolved = doResolve();
    PsiReference reference = PyResolveTestFixture.findReferenceByMarker(resolve.get().getFixture().getFile());
    assertEquals(reference.getElement(), resolved);
  }
}
