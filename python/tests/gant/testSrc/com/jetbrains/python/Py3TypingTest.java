// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.intellij.idea.TestFor;
import com.intellij.lang.injection.InjectedLanguageManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiLanguageInjectionHost;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.types.PyClassType;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.PyTypedDictType;
import com.jetbrains.python.psi.types.PyUnionType;
import com.jetbrains.python.psi.types.TypeEvalContext;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixture.assertType;
import static com.jetbrains.python.fixtures.PyTestFixture.withNewAnyTypeEnabled;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * legacy, use a `PyCodeInsightTestCase` suite
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Layers.Functional
public class Py3TypingTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testStringLiteralInjection() {
    doTestInjectedText("""
                         class C:
                             def foo(self, expr: '<caret>C'):
                                 pass
                         """,
                       "C");
  }

  @Test
  public void testStringLiteralInjectionParameterizedType() {
    doTestInjectedText("""
                         from typing import Union, List
                         
                         class C:
                             def foo(self, expr: '<caret>Union[List[C], C]'):
                                 pass
                         """,
                       "Union[List[C], C]");
  }

  // PY-37515
  @Test
  public void testNoStringLiteralInjectionUnderCall() {
    doTestNoInjectedText("x: call('<caret>List[str]')");
  }

  @TestFor(issues="PY-82245")
  @Test
  public void testStringLiteralInjectionUnderCallWithNestedTypeForm() {
    doTestInjectedText("x: call(set['<caret>str'])");
  }

  @TestFor(issues="PY-88670")
  @Test
  public void testStringLiteralInjectionBaseClasses() {
    doTestInjectedText("class A(set['<caret>int']): pass");
  }

  @TestFor(issues="PY-82245")
  @Test
  public void testStringLiteralInjectionNestedSubscriptionBaseClass() {
    doTestInjectedText("class A(set[set['<caret>int']]): pass");
  }

  @TestFor(issues="PY-88670")
  @Test
  public void testNoStringLiteralInjectionForNonTypeBaseClass() {
    doTestNoInjectedText("class A(namedtuple('Model', '<caret>int')): pass");
  }

  @TestFor(issues="PY-88670")
  @Test
  public void testNoStringLiteralInjectionForNonGenericMetaclass() {
    doTestNoInjectedText(
      """
        class M(type):
            def __getitem__(self, item): ...
        
        class A(metaclass=M): pass
        
        print(A["<caret>foo"])
        """);
  }

  @TestFor(issues="PY-90391")
  @Test
  public void testNoInjectionWithClassKeywordArguments() {
    doTestNoInjectedText("class A(a=\"te<caret>st\"): ...");
    doTestNoInjectedText("class A(a=[\"te<caret>st\"]): ...");
  }

  // PY-15810
  @Test
  public void testNoStringLiteralInjectionForNonTypingStrings() {
    doTestNoInjectedText("""
                           class C:
                               def foo(self, expr: '<caret>foo bar'):
                                   pass
                           """);
  }

  // PY-42334
  @Test
  public void testStringLiteralInjectionForExplicitTypeAlias() {
    doTestInjectedText("""
                         from typing import TypeAlias
                         
                         Alias: TypeAlias = 'any + <caret>text'""",
                       "any + text");
  }

  // PY-42334
  @Test
  public void testStringLiteralInjectionForExplicitTypeAliasUsingTypeComment() {
    doTestInjectedText("""
                         from typing import TypeAlias
                         
                         Alias = 'any + <caret>text'  # type: TypeAlias""",
                       "any + text");
  }

  // PY-22620
  @Test
  public void testVariableTypeCommentInjectionTuple() {
    doTestInjectedText("x, y = undefined()  # type: int,<caret> int",
                       "int, int");
  }

  // PY-21195
  @Test
  public void testVariableTypeCommentWithSubsequentComment() {
    doTestInjectedText("x, y = undefined()  # type: int,<caret> str # comment",
                       "int, str");
  }

  // PY-21195
  @Test
  public void testVariableTypeCommentWithSubsequentCommentWithoutSpacesInBetween() {
    doTestInjectedText("x, y = undefined()  # type: int,<caret> str# comment",
                       "int, str");
  }

  // PY-22620
  @Test
  public void testVariableTypeCommentInjectionParenthesisedTuple() {
    doTestInjectedText("x, y = undefined()  # type: (int,<caret> int)",
                       "(int, int)");
  }

  // PY-22620
  @Test
  public void testForTypeCommentInjectionTuple() {
    doTestInjectedText("for x, y in undefined():  # type: int,<caret> int\n" +
                       "    pass",
                       "int, int");
  }

  // PY-22620
  @Test
  public void testWithTypeCommentInjectionTuple() {
    doTestInjectedText("with undefined() as (x, y):  # type: int,<caret> int\n" +
                       "    pass",
                       "int, int");
  }

  // PY-18726
  @Test
  public void testFunctionTypeCommentBadCallableParameter1() {
    doTest("(...) -> int",
           """
             from typing import Callable, Tuple
             
             def f(cb):
                 # type: (Callable[Tuple[bool, str], int]) -> None
                 expr = cb""");
  }

  // PY-18726
  @Test
  public void testFunctionTypeCommentBadCallableParameter2() {
    doTest("(bool, int) -> Unknown",
           """
             from typing import Callable, Tuple
             
             def f(cb):
                 # type: (Callable[[bool, int], [int]]) -> None
                 expr = cb""");
  }

  // PY-24990
  public void _testClsAnnotationReceiverUnionType() {
    doTest("Union[A, B]",
           """
             from typing import TypeVar, Type
             
             T = TypeVar('T')
             
             class Base:
                 @classmethod
                 def factory(cls: Type[T]) -> T:
                     pass
             
             class A(Base):
                 pass
             
             class B(Base):
                 pass
             
             expr = (A or B).factory()""");
  }

  // PY-35235
  @Test
  public void testNoStringLiteralInjectionForTypingLiteral() {
    doTestNoInjectedText("""
                           from typing import Literal
                           a: Literal["f<caret>oo"]
                           """);

    doTestNoInjectedText("""
                           from typing import Literal
                           a: Literal[42, "f<caret>oo", True]
                           """);

    doTestNoInjectedText("""
                           from typing import Literal
                           MyType = Literal[42, "f<caret>oo", True]
                           a: MyType
                           """);

    doTestNoInjectedText("""
                           from typing import Literal, TypeAlias
                           MyType: TypeAlias = Literal[42, "f<caret>oo", True]
                           """);

    doTestNoInjectedText("""
                           import typing
                           a: typing.Literal["f<caret>oo"]
                           """);
  }

  // PY-41847
  @Test
  public void testNoStringLiteralInjectionForTypingAnnotated() {
    doTestNoInjectedText("""
                           from typing import Annotated
                           MyType = Annotated[str, "f<caret>oo", True]
                           a: MyType
                           """);

    doTestNoInjectedText("""
                           from typing import Annotated
                           a: Annotated[int, "f<caret>oo", True]
                           """);

    doTestInjectedText("from typing import Annotated\n" +
                       "a: Annotated['Forward<caret>Reference', 'foo']",
                       "ForwardReference");
  }

  // PY-35370
  @Test
  public void testAnyArgumentsCallableInTypeComment() {
    doTestInjectedText("from typing import Callable\n" +
                       "a = b  # type: Call<caret>able[..., int]",
                       "Callable[..., int]");
  }

  // PY-56541
  @Test
  public void testRecursiveTypedDictDeclarations() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    //RecursionManager.assertOnRecursionPrevention(getTestRootDisposable());
    StringBuilder text = new StringBuilder("""
                                             from __future__ import annotations
                                             from typing import TypedDict, Union
                                             """);
    int typedDictCount = 30;
    for (int i = 1; i <= typedDictCount; i++) {
      text.append(String.format("""
                                  class D%d(TypedDict):
                                      key%d: Alias
                                  """, i, i));
    }
    text.append("Alias = Union[");
    for (int i = 1; i <= typedDictCount; i++) {
      text.append("D").append(i).append(", ");
    }
    text.append("]\n");
    text.append("expr: D1\n");

    myFixture.configureByText(PythonFileType.INSTANCE, text.toString());
    PyExpression expr = ReadAction.computeBlocking(() -> myFixture.findElementByText("expr", PyExpression.class));
    TypeEvalContext codeAnalysis = ReadAction.computeBlocking(() -> TypeEvalContext.codeAnalysis(expr.getProject(), expr.getContainingFile()));
    PyType type = ReadAction.computeBlocking(() -> codeAnalysis.getType(expr));
    assertInstanceOf(PyTypedDictType.class, type);
    assertTrue(countTypes(type) < 100);
  }

  public static int countTypes(@Nullable PyType type) {
    int result = 1;
    if (type instanceof PyUnionType pyUnionType) {
      for (PyType member : pyUnionType.getMembers()) {
        result += countTypes(member);
      }
    }
    else if (type instanceof PyClassType pyCollectionType) {
      for (PyType member : pyCollectionType.getTypeArguments()) {
        result += countTypes(member);
      }
    }
    return result;
  }

  // PY-76243
  @Test
  public void testGenericClassDeclaredInStubPackage() {
    py.get().runWithAdditionalClassEntryInSdkRoots("types/" + py.get().getTestName(false) + "/site-packages", () -> {
      doTest("MyClass[int]",
             """
               from pkg.mod import MyClass
               expr: MyClass[int]
               """);
    });
  }

  // PY-77940
  @Test
  public void testUnderscoredNameInPyiStub() {
    doMultiFileStubAwareTest("int", """
      from lib import f
      
      expr = f()
      """);
  }

  // PY-82869
  @Test
  public void testEscapedMultilineTypeHint() {
    doTest("int | str", """
      expr: '''
        int |
        str
      '''
      """);
  }

  // PY-87012
  @Test
  public void testLegacyTypeAliasesWithQuotedUnionTypesPreservedInStubs() {
    doMultiFileStubAwareTest("list[int | str]", """
      from mod import x
      
      expr = x
      """);
  }

  // PY-87012
  @Test
  public void testLegacyTypeAliasWithFullyQuotedTypeIsNotAllowed() {
    doMultiFileStubAwareTest("Unknown", """
      from mod import x
      
      expr = x
      """);
  }

  // PY-76922
  @Test
  public void testLegacyTypeAliasesWithQuotedIntersectionTypesPreservedInStubs() {
    doMultiFileStubAwareTest("list[int & str]", """
      from mod import x
      
      expr = x
      """);
  }

  @Test
  public void testPsiStubbedAny() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    withNewAnyTypeEnabled(() -> {
      py.get().runWithAdditionalFileInLibDir("other.py", """
        from typing import Any
        
        x: Any
        """, x -> {
        myFixture.configureByText(PythonFileType.INSTANCE, """
          from other import x
          
          expr = x
          """);
        final PyExpression expr = ReadAction.computeBlocking(() -> myFixture.findElementByText("expr", PyExpression.class));
        final TypeEvalContext codeAnalysis = ReadAction.computeBlocking(() -> TypeEvalContext.codeAnalysis(expr.getProject(), expr.getContainingFile()));
        assertType("Failed in code analysis context", "Any", expr, codeAnalysis);
      });
    });
  }

  @Test
  public void testPsiStubbedUnknown() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    withNewAnyTypeEnabled(() -> {
      py.get().runWithAdditionalFileInLibDir("other.py", """
        x = asdf
        """, x -> {
        myFixture.configureByText(PythonFileType.INSTANCE, """
          from other import x
          
          expr = x
          """);
        final PyExpression expr = ReadAction.computeBlocking(() -> myFixture.findElementByText("expr", PyExpression.class));
        final TypeEvalContext codeAnalysis = ReadAction.computeBlocking(() -> TypeEvalContext.codeAnalysis(expr.getProject(), expr.getContainingFile()));
        assertType("Failed in code analysis context", "Unknown", expr, codeAnalysis);
      });
    });
  }

  private void doTestNoInjectedText(@NotNull String text) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText(PythonFileType.INSTANCE, text);
    final InjectedLanguageManager languageManager = InjectedLanguageManager.getInstance(myFixture.getProject());
    final PsiLanguageInjectionHost host = ReadAction.computeBlocking(() -> languageManager.getInjectionHost(py.get().getElementAtCaret()));
    assertNull(host);
  }

  private void doTestInjectedText(@NotNull String text) {
    doTestInjectedText(text, null);
  }

  private void doTestInjectedText(@NotNull String text, String expected) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText(PythonFileType.INSTANCE, text);
    final InjectedLanguageManager languageManager = InjectedLanguageManager.getInstance(myFixture.getProject());
    final PsiLanguageInjectionHost host = ReadAction.computeBlocking(() -> languageManager.getInjectionHost(py.get().getElementAtCaret()));
    assertNotNull(host);
    final List<Pair<PsiElement, TextRange>> files = ReadAction.computeBlocking(() -> languageManager.getInjectedPsiFiles(host));
    assertNotNull(files);
    assertFalse(files.isEmpty());
    final PsiElement injected = files.get(0).getFirst();
    if (expected != null) {
      ReadAction.runBlocking(() -> assertEquals(expected, injected.getText()));
    }
    assertFalse(PsiTreeUtil.hasErrorElements(injected));
  }

  private void doTest(@NotNull String expectedType, @NotNull String text) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText(PythonFileType.INSTANCE, text);
    final PyExpression expr = ReadAction.computeBlocking(() -> myFixture.findElementByText("expr", PyExpression.class));
    final TypeEvalContext codeAnalysis = ReadAction.computeBlocking(() -> TypeEvalContext.codeAnalysis(expr.getProject(), expr.getContainingFile()));
    final TypeEvalContext userInitiated = ReadAction.computeBlocking(() -> TypeEvalContext.userInitiated(expr.getProject(), expr.getContainingFile()).withTracing());
    assertType("Failed in code analysis context", expectedType, expr, codeAnalysis);
    assertType("Failed in user initiated context", expectedType, expr, userInitiated);
  }

  private void doMultiFileStubAwareTest(@NotNull final String expectedType, @NotNull final String text) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject("types/" + py.get().getTestName(false), "");
    myFixture.configureByText(PythonFileType.INSTANCE, text);
    final PyExpression expr = ReadAction.computeBlocking(() -> myFixture.findElementByText("expr", PyExpression.class));

    final TypeEvalContext codeAnalysis = ReadAction.computeBlocking(() -> TypeEvalContext.codeAnalysis(expr.getProject(), expr.getContainingFile()));
    assertType("Failed in code analysis context", expectedType, expr, codeAnalysis);
    py.get().assertProjectFilesNotParsed(ReadAction.computeBlocking(() -> expr.getContainingFile()));

    final TypeEvalContext userInitiated = ReadAction.computeBlocking(() -> TypeEvalContext.userInitiated(expr.getProject(), expr.getContainingFile()).withTracing());
    assertType("Failed in user initiated context", expectedType, expr, userInitiated);
  }

  private void doMultiFileExpressionUnderCaretTest(@NotNull String expectedType, @NotNull String text) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject("types/" + py.get().getTestName(false), "");
    myFixture.configureByText(PythonFileType.INSTANCE, text);
    PyExpression expr = PsiTreeUtil.getParentOfType(myFixture.getFile().findElementAt(myFixture.getCaretOffset()), PyExpression.class);

    TypeEvalContext codeAnalysis = TypeEvalContext.codeAnalysis(expr.getProject(), expr.getContainingFile());
    assertType("Failed in code analysis context", expectedType, expr, codeAnalysis);
    py.get().assertProjectFilesNotParsed(expr.getContainingFile());

    TypeEvalContext userInitiated = TypeEvalContext.userInitiated(expr.getProject(), expr.getContainingFile()).withTracing();
    assertType("Failed in user initiated context", expectedType, expr, userInitiated);
  }
}
