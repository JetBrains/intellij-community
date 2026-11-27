// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyInspectionTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

/**
 * legacy suite. use `PyCodeInsightTestCase` suites instead
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyArgumentListInspection")
@Subsystems.Inspections
@Layers.Functional
public class Py2ArgumentListInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture, LanguageLevel.PYTHON27);
  private final TestFixture<PyInspectionTestFixture> inspection = pyInspectionFixture(moduleFixture, PyArgumentListInspection.class);

  @Test
  public void testBadarglist() {
    inspection.get().doTest();
  }

  // PY-73886
  @Test
  public void testBadarglistMultiFile() {
    inspection.get().doMultiFileTest();
  }
  
  @Test
  public void testKwargsMapToNothing() {
    inspection.get().doTest();
  }
  
  @Test
  public void testDecorators() {
    inspection.get().doTest();
  }

  @Test
  public void testDecoratorsPy3K() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON34, () -> inspection.get().doTest());
  }

  // PY-19130
  @Test
  public void testClassDecoratedThroughDecorator() {
    inspection.get().doTest();
  }

  // PY-19130
  @Test
  public void testClassDecoratedThroughCall() {
    inspection.get().doTest();
  }
  
  @Test
  public void testTupleVsLiteralList() {
    inspection.get().doTest();
  }

  // PY-312
  @Test
  public void testInheritedInit() {
    inspection.get().doTest();
  }

  // PY-428
  @Test
  public void testBadDecorator() {
    inspection.get().doTest();
  }
  
  @Test
  public void testImplicitResolveResult() {
    inspection.get().doTest();
  }
  
  @Test
  public void testCallingClassDefinition() {
    inspection.get().doTest();
  }
  
  @Test
  public void testPy1133() {
    inspection.get().doTest();
  }
  
  @Test
  public void testPy2005() {
    inspection.get().doTest();
  }
  
  @Test
  public void testPy1268() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON34, () -> inspection.get().doTest());
  }
  
  @Test
  public void testInstanceMethodAsLambda() {
    inspection.get().doTest();
  }

  @Test
  public void testClassMethodMultipleDecorators() {
    inspection.get().doTest();
  }

  // PY-19412
  @Test
  public void testReassignedViaClassMethod() {
    inspection.get().doTest();
  }

  // PY-2294
  @Test
  public void testTuples() {
    inspection.get().doTest();
  }

  // PY-2460
  @Test
  public void testNestedClass() {
    inspection.get().doTest();
  }

  // PY-2622
  @Test
  public void testReassignedMethod() {
    inspection.get().doTest();
  }

  @Test
  public void testConstructorQualifiedByModule() {
    inspection.get().doTest();
  }

  // PY-3623
  @Test
  public void testFunctionStoredInInstance() {
    inspection.get().doTest();
  }

  // PY-4419
  @Test
  public void testUnresolvedSuperclass() {
    inspection.get().doTest();
  }

  // PY-4897
  @Test
  public void testMultipleInheritedConstructors() {
    inspection.get().doTest();
  }

  @Test
  public void testArgs() {
    inspection.get().doTest();
  }

  // PY-9080
  @Test
  public void testMultipleInheritedConstructorsMRO() {
    inspection.get().doTest();
  }

  // PY-9978
  @Test
  public void testXRange() {
    inspection.get().doTest();
  }

  // PY-9978
  @Test
  public void testSlice() {
    inspection.get().doTest();
  }

  @Test
  public void testPy3k() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON34, () -> inspection.get().doTest());
  }

  // PY-9664
  @Test
  public void testFloatConstructor() {
    inspection.get().doTest();
  }

  // PY-10601
  @Test
  public void testDecoratedChangedParameters() {
    inspection.get().doTest();
  }

  // PY-9605
  @Test
  public void testPropertyReturnsCallable() {
    inspection.get().doTest();
  }

  // PY-11162
  @Test
  public void testUnicodeConstructor() {
    inspection.get().doTest();
  }

  // PY-11169
  @Test
  public void testDictFromKeys() {
    inspection.get().doTest();
  }

  // PY-9934
  @Test
  public void testParameterWithDefaultAfterKeywordContainer() {
    inspection.get().doTest();
  }

  // PY-10351
  @Test
  public void testParameterWithDefaultAfterKeywordContainer2() {
    inspection.get().doTest();
  }

  // PY-18275
  @Test
  public void testStrFormat() {
    inspection.get().doTest();
  }

  // PY-21083
  @Test
  public void testFloatFromhex() {
    inspection.get().doTest();
  }

  @Test
  public void testMultiResolveWhenOneResultIsDecoratedFunction() {
    inspection.get().doTest();
  }

  @Test
  public void testMultiResolveWhenOneResultIsDunderInitInDecoratedClass() {
    // Implement after fixing PY-20057
  }

  @Test
  public void testMultiResolveWhenOneResultDoesNotHaveUnmappedArguments() {
    inspection.get().doTest();
  }

  @Test
  public void testMultiResolveWhenOneResultDoesNotHaveUnmappedParameters() {
    inspection.get().doTest();
  }

  @Test
  public void testMultiResolveWhenAllResultsHaveUnmappedArguments() {
    inspection.get().doTest();
  }

  @Test
  public void testMultiResolveWhenAllResultsHaveUnmappedParameters() {
    inspection.get().doTest();
  }

  @Test
  public void testUnfilledSentinelInBuiltinIter() {
    inspection.get().doTest();
  }

  @Test
  public void testUnfilledDefaultInBuiltinNext() {
    inspection.get().doTest();
  }

  @Test
  public void testUnfilledIter4InBuiltinZip() {
    inspection.get().doTest();
  }

  @Test
  public void testUnfilledIter2InBuiltinMap() {
    inspection.get().doTest();
  }

  // PY-22507
  @Test
  public void testTimetupleOnAssertedDate() {
    inspection.get().doMultiFileTest("b.py");
  }

  // PY-23069
  @Test
  public void testDunderNewCallInDictInheritor() {
    inspection.get().doTest();
  }

  // PY-22767
  @Test
  public void testBuiltinZip() {
    inspection.get().doTest();
  }

  // PY-19293, PY-22102
  @Test
  public void testInitializingTypingNamedTuple() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> inspection.get().doTest());
  }

  // PY-24099
  @Test
  public void testInitializingTypingNamedTupleWithDefaultValues() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> inspection.get().doTest());
  }

  // PY-4344, PY-8422, PY-22269, PY-22740
  @Test
  public void testInitializingCollectionsNamedTuple() {
    inspection.get().doTest();
  }

  // PY-26007
  @Test
  public void testInitializingCollectionsNamedTupleInheritor() {
    inspection.get().doTestByText("""
                   from collections import namedtuple

                   nt = namedtuple("nt", "f1 f2")

                   class mynt(nt):
                       def __new__(cls, p1):
                           # expected: explicit namedtuple's __init__ and __new__ are not supported yet
                           return nt.__new__(cls, p1, <warning descr="Unexpected argument">10</warning>)

                   mynt(1)""");
  }

  // PY-22971
  @Test
  public void testOverloadsAndImplementationInClass() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON35, () -> inspection.get().doTest());
  }

  // PY-22971
  @Test
  public void testTopLevelOverloadsAndImplementation() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON35, () -> inspection.get().doTest());
  }

  // PY-22971
  @Test
  public void testOverloadsAndImplementationInImportedClass() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON35, () -> inspection.get().doMultiFileTest("b.py"));
  }

  // PY-22971
  @Test
  public void testOverloadsAndImplementationInImportedModule() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON35, () -> inspection.get().doMultiFileTest("b.py"));
  }

  @Test
  public void testTypingCallableCall() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON35, () -> inspection.get().doTest());
  }

  // PY-24286
  @Test
  public void testBuiltinLong() {
    inspection.get().doTest();
  }

  // PY-24930
  @Test
  public void testCallOperator() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON35, () -> inspection.get().doTest());
  }

  // PY-16968
  @Test
  public void testKwargsAgainstKeywordOnly() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> inspection.get().doTest());
  }

  // PY-26023
  @Test
  public void testAbstractMethod() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON34, () -> inspection.get().doTest());
  }

  // PY-27148
  @Test
  public void testCollectionsNamedTupleReplace() {
    inspection.get().doTest();
  }

  // PY-27148
  @Test
  public void testTypingNamedTupleReplace() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> inspection.get().doTest());
  }

  @Test
  public void testInitializingImportedTypingNamedTupleInheritor() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON37, () -> inspection.get().doMultiFileTest());
  }

  // PY-29929
  @Test
  public void testInitializingImportedDataclass() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON37, () -> inspection.get().doMultiFileTest());
  }

  // PY-25497
  @Test
  public void testObjectMethodInPossiblyInheritanceChain() {
    inspection.get().doTest();
  }

  // PY-28127
  @Test
  public void testInitializingTypeVar() {
    inspection.get().doTest();
  }

  // PY-30182
  @Test
  public void testAnotherMethodIsWrappedIntoStatic() {
    inspection.get().doMultiFileTest();
  }

  // PY-35512
  @Test
  public void testPositionalOnlyParameters() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON38, () -> inspection.get().doTest());
  }

  // PY-36008
  @Test
  public void testTypedDict() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON38, () -> inspection.get().doTest());
  }

  // PY-36008
  @Test
  public void testTypedDictKeywordArguments() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON38, () -> inspection.get().doTest());
  }

  // PY-36008
  @Test
  public void testTypedDictMethods() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON38, () -> inspection.get().doTest());
  }

  // PY-36008
  @Test
  public void testTypedDictWithTotal() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON38, () -> inspection.get().doTest());
  }

  // PY-36008
  @Test
  public void testTypedDictWithInheritance() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON38, () -> inspection.get().doTest());
  }

  // PY-36008
  @Test
  public void testTypedDictAlternativeSyntaxDefinition() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON38, () -> inspection.get().doTest());
  }

  // PY-36008
  @Test
  public void testTypedDictAlternativeSyntaxUsage() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON38, () -> inspection.get().doTest());
  }

  // PY-39404
  @Test
  public void testImportedTypedDict() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON38, () -> inspection.get().doMultiFileTest());
  }

  // PY-17877
  @Test
  public void testMetaclassHavingDunderCall() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.getLatest(),
      () -> inspection.get().doTestByText("""
                           class MetaFoo(type):
                             def __call__(cls, p3, p4):
                               # type: (...) -> object
                               print(f'MetaFoo.__call__: {cls}, {p3}, {p4}')

                           class Foo(metaclass=MetaFoo):
                             pass

                           class SubFoo(Foo):
                             def __new__(self, p1, p2):
                               # This never gets called
                               print(f'SubFoo.__new__: {p1}, {p2}')

                           sub = SubFoo(1<warning descr="Parameter 'p4' unfilled">)</warning>
                           foo = Foo(3<warning descr="Parameter 'p4' unfilled">)</warning>""")
    );
  }

  // PY-17877, PY-41380
  @Test
  public void testNotMetaclassHavingSelfArgsKwargsDunderCall() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.getLatest(),
      () -> inspection.get().doTestByText("""
                           class MetaFoo(type):
                             def __call__(cls, *args, **kwargs):
                               print(f'MetaFoo.__call__: {cls}, {args}, {kwargs}')
                               return super(MetaFoo, cls).__call__(*args, **kwargs)

                           class Foo(metaclass=MetaFoo):
                             pass

                           class SubFoo(Foo):
                             def __init__(self, p1, p2):
                               print(f'SubFoo.__init__: {p1}, {p2}')

                           foo = Foo()
                           sub = SubFoo(1<warning descr="Parameter 'p2' unfilled">)</warning>""")
    );
  }

  // PY-43915
  @Test
  public void testWeakUnionClassMethodParameters() {
    inspection.get().doTest();
  }

  // PY-49946
  @Test
  public void testInitializingDataclassKwOnlyOnClass() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON310, () -> inspection.get().doTest());
  }

  // PY-49946
  @Test
  public void testInitializingDataclassKwOnlyOnField() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON310, () -> inspection.get().doTest());
  }

  // PY-78250
  @Test
  public void testInitializingGenericDataclassWithDefaultType() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON313, () -> inspection.get().doTest());
  }

  // PY-78250
  @Test
  public void testInitializingGenericDataclassWithDefaultTypeNoArgument() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON313, () -> inspection.get().doTest());
  }

  // PY-85421
  @Test
  public void testTypedDictExtraItemsInArgumentList() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON313, () -> inspection.get().doTestByText(
      """
      from typing_extensions import TypedDict
      
      class MovieNoExtra(TypedDict):
          name: str
      
      MovieNoExtra(name="No Country for Old Men")
      MovieNoExtra(name="No Country for Old Men", <warning descr="Unexpected argument">novel_adaptation=True</warning>)
      
      class Movie(TypedDict, extra_items=bool):
          name: str
      
      Movie(name="No Country for Old Men", novel_adaptation=True)
      """
    ));
  }

  // PY-85421
  @Test
  public void testClosedTypedDictRejectsExtraKeywordArguments() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON313, () -> inspection.get().doTestByText(
      """
      from typing_extensions import TypedDict
      from typing import Never
      
      class ClosedMovie(TypedDict, closed=True):
          name: str
      
      class ExplicitNeverMovie(TypedDict, extra_items=Never):
          name: str
      
      ExplicitNeverMovie(name="No Country for Old Men")  # OK
      ExplicitNeverMovie(name="No Country for Old Men", <warning descr="Unexpected argument">year=2007</warning>)
      
      ClosedMovie(name="No Country for Old Men")  # OK
      ClosedMovie(name="No Country for Old Men", <warning descr="Unexpected argument">year=2007</warning>)
      """
    ));
  }

  // PY-73102
  @Test
  public void testDeprecatedCall() {
    inspection.get().doMultiFileTest("client.py");
  }
}
