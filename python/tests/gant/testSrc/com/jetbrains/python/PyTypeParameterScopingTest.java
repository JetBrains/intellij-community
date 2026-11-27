// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.QualifiedName;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyTypedElement;
import com.jetbrains.python.psi.resolve.PyResolveUtil;
import com.jetbrains.python.psi.types.PyCallableType;
import com.jetbrains.python.psi.types.PyClassLikeType;
import com.jetbrains.python.psi.types.PyClassType;
import com.jetbrains.python.psi.types.PyFunctionType;
import com.jetbrains.python.psi.types.PyTupleType;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.PyTypeChecker;
import com.jetbrains.python.psi.types.PyTypeParameterType;
import com.jetbrains.python.psi.types.TypeEvalContext;
import one.util.streamex.StreamEx;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixture.assertNotParsed;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Layers.Functional
public class PyTypeParameterScopingTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testFunctionDeclaresOwnTypeVarInAnnotation() {
    assertTypeParameterOwner("func", "func",
                             """
                               from typing import TypeVar

                               T = TypeVar('T')

                               def func(x: T) -> T:
                                   pass
                               """
    );
  }

  @Test
  public void testFunctionDeclaresOwnTypeVarInReturnTypeAnnotation() {
    assertTypeParameterOwner("func", "func",
                             """
                               from typing import TypeVar

                               T = TypeVar('T')

                               def func() -> T:
                                   pass
                               """
    );
  }

  @Test
  public void testFunctionDeclaresOwnTypeVarInTypeComment() {
    assertTypeParameterOwner("func", "func",
                             """
                               from typing import TypeVar

                               T = TypeVar('T')

                               def func(x):
                                   # type: (T) -> T
                                   pass
                               """
    );
  }

  @Test
  public void testFunctionDeclaresOwnTypeVarInReturnTypeComment() {
    assertTypeParameterOwner("func", "func",
                             """
                               from typing import TypeVar

                               T = TypeVar('T')

                               def func():
                                   # type: () -> T
                                   pass
                               """
    );
  }

  @Test
  public void testFunctionDeclaresOwnTypeVarInDocstring() {
    assertTypeParameterOwner("func", "func",
                             """
                               def func(x):
                                   ""\"
                                   :type x: T\s
                                   :rtype: T
                                   ""\"
                                   pass
                               """
    );
  }

  @Test
  public void testFunctionDeclaresOwnTypeVarInReturnTypeDocstring() {
    assertTypeParameterOwner("func", "func",
                             """
                               def func():
                                   ""\"
                                   :rtype: T
                                   ""\"
                                   pass
                               """
    );
  }

  @Test
  public void testMethodUsesTypeVarOfItsClassInAnnotation() {
    assertTypeParameterOwner("C.m", "C",
                             """
                               from typing import Generic, TypeVar

                               T = TypeVar('T')

                               class C(Generic[T]):
                                   def m(self, x: T) -> T:
                                       pass
                               """
    );
  }

  @Test
  public void testMethodUsesTypeVarOfItsClassInTypeComment() {
    assertTypeParameterOwner("C.m", "C",
                             """
                               from typing import Generic, TypeVar

                               T = TypeVar('T')

                               class C(Generic[T]):
                                   def m(self):
                                       # type: (T) -> T
                                       pass
                               """
    );
  }

  @Test
  public void testMethodUsesTypeVarOfItsClassInDocstring() {
    assertTypeParameterOwner("C.m", "C",
                             """
                               class C:
                                   def __init__(self, x):
                                       ""\"
                                       :type x: T\s
                                       :rtype: C[T]
                                       ""\"
                                       pass

                                   def m(self):
                                       ""\"
                                       :rtype: T\s
                                       ""\"
                                       pass
                               """
    );
  }

  @Test
  public void testMethodDeclaresOwnTypeVarInAnnotation() {
    assertTypeParameterOwner("C.m", "C.m",
                             """
                               from typing import Generic, TypeVar

                               T = TypeVar('T')
                               V = TypeVar('V')

                               class C(Generic[T]):
                                   def m(self, x: V) -> V:
                                       pass
                               """);
  }

  @Test
  public void testMethodDeclaresOwnTypeVarInTypeComment() {
    assertTypeParameterOwner("C.m", "C.m",
                             """
                               from typing import Generic, TypeVar

                               T = TypeVar('T')
                               V = TypeVar('V')

                               class C(Generic[T]):
                                   def m(self):
                                       # type: (V) -> V
                                       pass
                               """);
  }

  @Test
  public void testMethodDeclaresOwnTypeVarInDocstring() {
    assertTypeParameterOwner("C.m", "C.m",
                             """
                               class C:
                                   def __init__(self, x):
                                       ""\"
                                       :type x: T\s
                                       :rtype: C[T]
                                       ""\"
                                       pass

                                   def m(self, x):
                                       ""\"
                                       :type x: U
                                       :rtype: U
                                       ""\"
                                       pass
                               """
    );
  }

  @Test
  public void testClassAttributeUsesTypeVarOfItsClassInAnnotation() {
    assertTypeParameterOwner("C.attr", "C",
                             """
                               from typing import Generic, TypeVar

                               T = TypeVar('T')

                               class C(Generic[T]):
                                   attr: T
                               """);
  }

  @Test
  public void testClassAttributeUsesTypeVarOfItsClassInTypeComment() {
    assertTypeParameterOwner("C.attr", "C",
                             """
                               from typing import Generic, TypeVar

                               T = TypeVar('T')

                               class C(Generic[T]):
                                   attr: T
                               """);
  }

  @Test
  public void testInstanceAttributeUsesTypeVarOfItsClassInAnnotation() {
    assertTypeParameterOwner("C.attr", "C",
                             """
                               from typing import Generic, TypeVar

                               T = TypeVar('T')

                               class C(Generic[T]):
                                   def __init__(self):
                                       self.attr: T = ...
                               """);
  }

  @Test
  public void testInstanceAttributeUsesTypeVarOfItsClassAlsoUsedInConstructorInAnnotation() {
    assertTypeParameterOwner("C.attr", "C",
                             """
                               from typing import Generic, TypeVar

                               T = TypeVar('T')

                               class C(Generic[T]):
                                   def __init__(self, p: T):
                                       self.attr: T = p
                               """);
  }

  @Test
  public void testInstanceAttributeUsesOwnTypeVarOfConstructorInAnnotation() {
    assertTypeParameterOwner("C.attr", "C.__init__",
                             """
                               from typing import Generic, TypeVar

                               T = TypeVar('T')
                               T2 = TypeVar('T2')

                               class C(Generic[T]):
                                   def __init__(self, p: T2):
                                       self.attr: T2 = p
                               """);
  }

  @Test
  public void testFunctionUsesTypeVarOfEnclosingFunction() {
    assertTypeParameterOwner("dec.g", "dec",
                             """
                               from typing import TypeVar

                               T = TypeVar('T')

                               def dec(x: T):
                                   def g(func) -> T:
                                       ...
                                   return g
                               """);
  }

  @Test
  public void testFunctionUsesTypeVarOfNotImmediateEnclosingFunction() {
    assertTypeParameterOwner("f.intermediate.g", "f",
                             """
                               from typing import Generic, TypeVar

                               T1 = TypeVar('T1')

                               def f(x: T1) -> None:
                                   def intermediate(x: T1) -> T1:
                                       def g(x: T1) -> T1:
                                           ...
                               """);
  }

  @Test
  public void testFunctionUsesTypeVarOfEnclosingMethodClass() {
    assertTypeParameterOwner("C.method.f", "C",
                             """
                               from typing import Generic, TypeVar

                               T = TypeVar('T')

                               class C(Generic[T]):
                                   def method(self, x: T) -> None:
                                       def f() -> T:
                                           ...
                               """);
  }

  @Test
  public void testMethodCannotUseTypeVarOfEnclosingFunctionAlsoDefinedInItsClass() {
    assertTypeParameterOwner("f.C.method", "f.C",
                             """
                               from typing import Generic, TypeVar

                               T = TypeVar('T')

                               def f(x: T):
                                   class C(Generic[T]):
                                       def method(self) -> T:
                                           ...
                               """);
  }

  @Test
  public void testClassCannotUseTypeVarOfEnclosingFunction() {
    assertTypeParameterOwner("f.C", "f.C",
                             """
                               from typing import Generic, TypeVar

                               T = TypeVar('T')

                               def f(x: T):
                                   class C(Generic[T]):
                                       ...
                               """);
  }

  @Test
  public void testSelfTypeScope() {
    assertTypeParameterOwner("C.m", "C",
                             """
                               from typing import Self
                               
                               class C:
                                   def m(self) -> Self:
                                       ...
                               """);
  }

  @Test
  public void testFunctionDeclaresOwnParamSpec() {
    assertTypeParameterOwner("func", "func",
                             """
                               from typing import Callable, ParamSpec
                                     
                               P = ParamSpec('P')
                                     
                               def func(c: Callable[P, int]) -> Callable[P, str]:
                                   ...
                               """);
  }

  @Test
  public void testMethodDeclaresOwnParamSpec() {
    assertTypeParameterOwner("C.method", "C.method",
                             """
                               from typing import Callable, ParamSpec
                                                            
                               P = ParamSpec('P')
                                     
                               class C:
                                   def method(c: Callable[P, int]) -> Callable[P, str]:
                                       ...
                               """);
  }

  @Test
  public void testMethodUsesParamSpecOfItsClass() {
    assertTypeParameterOwner("C.method", "C",
                             """
                               from typing import Callable, Generic, ParamSpec
                                                            
                               P = ParamSpec('P')
                                                            
                               class C(Generic[P]):
                                   def method(c: Callable[P, int]) -> Callable[P, str]:
                                       ...
                               """);
  }

  @Test
  public void testClassDeclaresOwnParamSpec() {
    assertTypeParameterOwner("C", "C",
                             """
                               from typing import Generic, ParamSpec
                                                            
                               P = ParamSpec('P')
                                                            
                               class C(Generic[P]):
                                   ...
                               """);
  }

  @Test
  public void testFunctionDeclaresOwnTypeVarTuple() {
    assertTypeParameterOwner("func", "func",
                             """
                              from typing import TypeVarTuple
                               
                              Ts = TypeVarTuple('Ts')
                               
                              def func(xs: tuple[*Ts]) -> tuple[*Ts]:
                                  pass
                              """);
  }

  @Test
  public void testMethodDeclaresOwnTypeVarTuple() {
    assertTypeParameterOwner("C.m", "C.m",
                             """
                               from typing import TypeVarTuple
                                                             
                               Ts = TypeVarTuple('Ts')
                                                            
                               class C:
                                   def m(self, xs: tuple[*Ts]) -> tuple[*Ts]:
                                       pass
                               """);
  }

  @Test
  public void testMethodUsesTypeVarTupleOfItsClass() {
    assertTypeParameterOwner("C.m", "C",
                             """
                               from typing import Generic, TypeVarTuple
                                                             
                               Ts = TypeVarTuple('Ts')
                                                            
                               class C(Generic[*Ts]):
                                   def m(self, xs: tuple[*Ts]) -> tuple[*Ts]:
                                       pass
                               """);
  }

  @Test
  public void testClassDeclaresItsOwnTypeVarTuple() {
    assertTypeParameterOwner("C", "C",
                             """
                               from typing import Generic, TypeVarTuple
                               
                               Ts = TypeVarTuple('Ts')
                               
                               class C(Generic[*Ts]):
                                   pass
                               """
    );
  }

  @Test
  public void testFunctionUsesTypeVarTupleOfEnclosingFunction() {
    assertTypeParameterOwner("dec.g", "dec",
                             """
                               from typing import TypeVarTuple

                               Ts = TypeVarTuple('Ts')

                               def dec(x: tuple[*Ts]):
                                   def g(func) -> tuple[*Ts]:
                                       ...
                                   return g
                               """);
  }

  // PY-61883
  @Test
  public void testFunctionDeclaresOwnTypeVarWithPEP695Syntax() {
    assertTypeParameterOwner("func", "func",
                             """
                               def func[T](x) -> T:
                                   pass
                               """
    );
  }

  // PY-61883
  @Test
  public void testMethodUsesTypeVarOfItsClassInAnnotationWithPEP695Syntax() {
    assertTypeParameterOwner("C.m", "C",
                             """
                               class C[T]:
                                   def m(self, x: T) -> T:
                                       pass
                               """
    );
  }

  // PY-61883
  @Test
  public void testMethodDeclaresOwnTypeVarWithPEP695Syntax() {
    assertTypeParameterOwner("C.m", "C.m",
                             """
                               class C[T]:
                                   def m[V](self, x: V) -> V:
                                       pass
                               """);
  }

  // PY-61883
  @Test
  public void testInstanceAttributeUsesTypeVarOfItsClassWithPEP695Syntax() {
    assertTypeParameterOwner("C.attr", "C",
                             """
                               class C[T]:
                                   def __init__(self):
                                       self.attr: T = ...
                               """);
  }

  // PY-61883
  @Test
  public void testClassDeclaresOwnParamSpecWithPEP695Syntax() {
    assertTypeParameterOwner("C", "C",
                             """                       
                               class C[**P]:
                                   ...
                               """);
  }

  // PY-61883
  @Test
  public void testFunctionUsesTypeVarOfEnclosingFunctionWithPEP695Syntax() {
    assertTypeParameterOwner("dec.g", "dec",
                             """
                               def dec[T](x: T):
                                   def g(func) -> T:
                                       ...
                                   return g
                               """);
  }

  // PY-61883
  @Test
  public void testFunctionUsesTypeVarOfEnclosingMethodClassWithPEP695Syntax() {
    assertTypeParameterOwner("C.method.f", "C",
                             """
                               class C[T]:
                                   def method(self, x: T) -> None:
                                       def f() -> T:
                                           ...
                               """);
  }

  private void assertTypeParameterOwner(@NotNull String elementQName, @NotNull String scopeOwnerQName, @NotNull String text) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    VirtualFile virtualFile;
    try {
      virtualFile = myFixture.getTempDirFixture().createFile("a.py", text);
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
    TypeEvalContext typeEvalContext = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
    PyFile pyFile = ReadAction.computeBlocking(() -> (PyFile)PsiManager.getInstance(myFixture.getProject()).findFile(virtualFile));

    ReadAction.runBlocking(() -> {
      QualifiedName elementQualifiedName = QualifiedName.fromDottedString(elementQName);
      PsiElement resolvedElement = resolveQualifiedName(pyFile, elementQualifiedName, typeEvalContext);
      assertNotNull(resolvedElement, elementQName);
      PyTypedElement typedElement = assertInstanceOf(PyTypedElement.class, resolvedElement);
      PyType type = typeEvalContext.getType(typedElement);
      if (type instanceof PyClassType classType) {
        PyClassType genericClassType = PyTypeChecker.findGenericDefinitionType(classType.getPyClass(), typeEvalContext);
        assertNotNull(genericClassType);
        type = genericClassType.getTypeArguments().get(0);
      }
      else if (type instanceof PyFunctionType functionType) {
        type = functionType.getReturnType(typeEvalContext);
        if (type instanceof PyCallableType callableType && !(type instanceof PyClassLikeType)) {
          // For ParamSpecs, they cannot appear as a standalone type
          type = callableType.getParameters(typeEvalContext).get(0).getType(typeEvalContext);
        }
      }
      if (type instanceof PyTupleType tupleType) {
        type = tupleType.getElementType(0);
      }
      PyTypeParameterType typeVar = assertInstanceOf(PyTypeParameterType.class, type);
      QualifiedName ownerQualifiedName = QualifiedName.fromDottedString(scopeOwnerQName);
      PsiElement owner = resolveQualifiedName(pyFile, ownerQualifiedName, typeEvalContext);
      assertNotNull(owner, scopeOwnerQName);
      assertEquals(owner, typeVar.getScopeOwner());

      assertNotParsed(pyFile);
    });
  }

  private static @Nullable PsiElement resolveQualifiedName(@NotNull PyFile pyFile,
                                                           @NotNull QualifiedName elementQName,
                                                           @NotNull TypeEvalContext typeEvalContext) {
    List<PsiElement> resolvedByQualifiedName = ReadAction.computeBlocking(() -> PyResolveUtil.resolveQualifiedNameInScope(elementQName, pyFile, typeEvalContext));
    if (!resolvedByQualifiedName.isEmpty()) return assertThat(resolvedByQualifiedName).singleElement().actual();
    return findInStubTreeByScopePath(pyFile, elementQName);
  }

  private static @Nullable PsiElement findInStubTreeByScopePath(@NotNull PyFile file, @NotNull QualifiedName scopePath) {
    PsiElement topLevelAttr = file.findExportedName(scopePath.getFirstComponent());
    return StreamEx.of(scopePath.removeHead(1).getComponents()).foldLeft(topLevelAttr, (element, name) -> {
      if (element == null) return null;
      List<PsiNamedElement> namedStubChildren = PsiTreeUtil.getStubChildrenOfTypeAsList(element, PsiNamedElement.class);
      return ContainerUtil.find(namedStubChildren, child -> child.getName().equals(name));
    });
  }
}
