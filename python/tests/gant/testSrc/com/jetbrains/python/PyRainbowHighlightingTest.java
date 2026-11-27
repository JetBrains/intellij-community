// Copyright 2000-2017 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Components;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Components.Highlighting
@Layers.Functional
public class PyRainbowHighlightingTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  // positive tests

  @Test
  public void testParameters() {
    doTest("""
             def foo(<rainbow color='ff000001'>p1</rainbow>, <rainbow color='ff000002'>p2</rainbow>):
                 print <rainbow color='ff000001'>p1</rainbow>
                 print <rainbow color='ff000002'>p2</rainbow>""");
  }

  @Test
  public void testParameterReassignmentDoesntChangeColors() {
    doTest("""
             def foo(<rainbow color='ff000001'>p</rainbow>):
                 print <rainbow color='ff000001'>p</rainbow>
                 <rainbow color='ff000001'>p</rainbow> = "2"
                 print <rainbow color='ff000001'>p</rainbow>""");
  }

  @Test
  public void testPositionalAndKeywordParameters() {
    doTest("""
             def foo(*<rainbow color='ff000003'>args</rainbow>, **<rainbow color='ff000004'>kwargs</rainbow>):
                 print <rainbow color='ff000003'>args</rainbow>
                 print <rainbow color='ff000004'>kwargs</rainbow>
             """);
  }

  @Test
  public void testLocalVariables() {
    doTest("""
             def foo():
                 <rainbow color='ff000001'>p1</rainbow> = "1"
                 <rainbow color='ff000002'>p2</rainbow> = "2"
                 print <rainbow color='ff000001'>p1</rainbow>
                 print <rainbow color='ff000002'>p2</rainbow>""");
  }

  @Test
  public void testLocalVariableReassignmentDoesntChangeColors() {
    doTest("""
             def foo():
                 <rainbow color='ff000001'>t</rainbow> = "1"
                 print <rainbow color='ff000001'>t</rainbow>
                 <rainbow color='ff000001'>t</rainbow> = "2"
                 print <rainbow color='ff000001'>t</rainbow>""");
  }

  @Test
  public void testTopLevelVariable() {
    doTest("""
             <rainbow color='ff000003'>a</rainbow> = 1
             def foo():
                 print <rainbow color='ff000003'>a</rainbow>""");
  }

  @Test
  public void testTopLevelVariableReassignmentDoesntChangeColors() {
    doTest("""
             <rainbow color='ff000003'>a</rainbow> = 10
             print <rainbow color='ff000003'>a</rainbow>
             <rainbow color='ff000003'>a</rainbow> = 11
             print <rainbow color='ff000003'>a</rainbow>""");
  }

  @Test
  public void testLocalLambdaParametersHaveOwnColors() {
    doTest("""
             def foo():
                 <rainbow color='ff000001'>l</rainbow> = 5
                 <rainbow color='ff000002'>m</rainbow> = 5
                 <rainbow color='ff000003'>n1</rainbow> = 10
                 <rainbow color='ff000004'>n2</rainbow> = 10
                 map(lambda <rainbow color='ff000002'>n1</rainbow>, <rainbow color='ff000001'>n2</rainbow>: <rainbow color='ff000002'>n1</rainbow> * <rainbow color='ff000001'>n2</rainbow>, zip(range(10), range(10)))""");
  }

  @Test
  public void testTopLevelLambdaParametersHaveOwnColors() {
    doTest("""
             <rainbow color='ff000004'>l</rainbow> = 5
             <rainbow color='ff000001'>m</rainbow> = 5
             <rainbow color='ff000002'>n1</rainbow> = 10
             <rainbow color='ff000003'>n2</rainbow> = 10
             map(lambda <rainbow color='ff000002'>n1</rainbow>, <rainbow color='ff000001'>n2</rainbow>: <rainbow color='ff000002'>n1</rainbow> * <rainbow color='ff000001'>n2</rainbow>, zip(range(10), range(10)))""");
  }

  @Test
  public void testSameNameLocalAndTopLevelVariableHaveDifferentColors() {
    doTest("""
             <rainbow color='ff000004'>l</rainbow> = 5
             <rainbow color='ff000001'>g</rainbow> = 10
             def foo():
                 <rainbow color='ff000004'>g</rainbow> = 20""");
  }

  @Test
  public void testSameNameLocalAndGlobalVariableHaveSameColors() {
    doTest("""
             <rainbow color='ff000004'>l</rainbow> = 5
             def foo():
                 global <rainbow color='ff000001'>g</rainbow>
                 <rainbow color='ff000001'>g</rainbow> = 20""");
  }

  @Test
  public void testSameNameOuterAndNonLocalVariableAndItsReferenceHaveSameColors() {
    py.get().runWithLanguageLevel(
      LanguageLevel.PYTHON34,
      () -> doTest("""
                     def outer():
                         <rainbow color='ff000001'>another</rainbow> = None
                         <rainbow color='ff000002'>another2</rainbow> = None
                         <rainbow color='ff000003'>another3</rainbow> = None
                         <rainbow color='ff000004'>from_outer</rainbow> = 1
                         def nested():
                             nonlocal <rainbow color='ff000004'>from_outer</rainbow>
                             print(<rainbow color='ff000004'>from_outer</rainbow>)
                     """)
    );
  }

  @Test
  public void testSameNameOuterAndNonLocalVariableAndItsReferenceAfterReassignmentHaveSameColors() {
    py.get().runWithLanguageLevel(
      LanguageLevel.PYTHON34,
      () -> doTest("""
                     def outer():
                         <rainbow color='ff000001'>another</rainbow> = None
                         <rainbow color='ff000002'>another2</rainbow> = None
                         <rainbow color='ff000003'>another3</rainbow> = None
                         <rainbow color='ff000004'>from_outer</rainbow> = 1
                         def nested():
                             nonlocal <rainbow color='ff000004'>from_outer</rainbow>
                             <rainbow color='ff000004'>from_outer</rainbow> = 2
                             print(<rainbow color='ff000004'>from_outer</rainbow>)
                     """)
    );
  }

  @Test
  public void testFakeSelfParameter() {
    doTest("def foo(<rainbow color='ff000001'>self</rainbow>):\n" +
           "    print <rainbow color='ff000001'>self</rainbow>");
  }

  @Test
  public void testVariableAfterAugAssignment() {
    doTest("""
             <rainbow color='ff000002'>index</rainbow> = 1
             <rainbow color='ff000002'>index</rainbow> += 1
             print(<rainbow color='ff000002'>index</rainbow>)""");
  }

  @Test
  public void testVariableInsideLambda() {
    doTest("<rainbow color='ff000004'>l</rainbow> = lambda <rainbow color='ff000004'>x</rainbow>: sum(<rainbow color='ff000002'>y</rainbow> * <rainbow color='ff000002'>y</rainbow> for <rainbow color='ff000002'>y</rainbow> in <rainbow color='ff000004'>x</rainbow>)");
  }

  // EA-96587
  @Test
  public void testEa96587() {
    doTest("""
             <rainbow color='ff000003'>a</rainbow> = 10
             <rainbow color='ff000003'>a</rainbow> += 10
             for <rainbow color='ff000004'>i</rainbow> in range(10):
                 <rainbow color='ff000003'>a</rainbow> += 10
                 <rainbow color='ff000003'>a</rainbow> += 10""");
  }

  // negative tests

  @Test
  public void testSelfParameter() {
    doTest("""
             class A:
                 def foo(self):
                     print self""");
  }

  @Test
  public void testAttributesAsReferences() {
    doTest("""
             class A:
                 def foo(self, <rainbow color='ff000001'>p</rainbow>):
                     print self.q
                     print <rainbow color='ff000001'>p</rainbow>.q""");
  }

  @Test
  public void testClassLevelAttributeAsReference() {
    doTest("""
             class A:
                 var_a = 10
                 def foo(self):
                     print self.var_a""");
  }

  @Test
  public void testAttributesAsTargets() {
    doTest("""
             class A:
                 def foo(self, <rainbow color='ff000001'>p</rainbow>):
                     self.q = 10
                     <rainbow color='ff000001'>p</rainbow>.q = 10""");
  }

  @Test
  public void testClassLevelAttributeAsTarget() {
    doTest("""
             class A:
                 var_a = 10
                 def foo(self):
                     self.var_a = 10""");
  }

  @Test
  public void testClassAsCallee() {
    doTest("""
             class A:
                 def foo(self):
                     print A()""");
  }

  @Test
  public void testFunctionAsCallee() {
    doTest("""
             def foo():
                 pass
             def bar():
                 print foo()""");
  }

  @Test
  public void testClassAsVariable() {
    doTest("""
             class A:
                 def foo(self):
                     print A""");
  }

  @Test
  public void testFunctionAsVariable() {
    doTest("""
             def foo():
                 pass
             def bar():
                 print foo""");
  }

  @Test
  public void testNoneAsReference() {
    doTest("<rainbow color='ff000001'>v</rainbow> = None");
  }

  @Test
  public void testNoneAsTarget() {
    doTest("None = object()");
  }

  @Test
  public void testTrueAsReference() {
    doTest("<rainbow color='ff000001'>v</rainbow> = True");
  }

  @Test
  public void testTrueAsTarget() {
    doTest("True = object()");
  }

  @Test
  public void testFalseAsReference() {
    doTest("<rainbow color='ff000001'>v</rainbow> = False");
  }

  @Test
  public void testFalseAsTarget() {
    doTest("False = object()");
  }

  @Test
  public void testParameterDefaultValue() {
    doTest("def foo(<rainbow color='ff000001'>p1</rainbow>=1):\n" +
           "    pass");
  }

  @Test
  public void testParameterTypeHint() {
    py.get().runWithLanguageLevel(
      LanguageLevel.PYTHON35,
      () -> doTest("def foo(<rainbow color='ff000001'>p1</rainbow>: int):\n" +
                   "    pass")
    );
  }

  // PY-60057
  @Test
  public void testNoEndlessResolveLoopForNonlocalTarget() {
    doTest("""
            def f():
                 nonlocal p
             """);
  }

  private void doTest(@NotNull String text) {
    py.get().getFixture().testRainbow(py.get().getTestName(true) + ".py", text, true, true);
  }
}
