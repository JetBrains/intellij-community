// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.idea.TestFor;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ArrayUtil;
import com.intellij.util.ArrayUtilRt;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyParameterInfoTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import one.util.streamex.StreamEx;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static com.jetbrains.python.fixtures.PyParameterInfoTestFixtures.pyParameterInfoFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

/**
 * Tests parameter info available via ^P at call sites.
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Layers.Functional
public class PyParameterInfoTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyParameterInfoTestFixture> paramInfo = pyParameterInfoFixture(moduleFixture);

  @Test
  public void testSimpleFunction() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(3);

    PsiElement arg1 = marks.get("<arg1>");
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg1.getTextOffset())).check("a, b, c", new String[]{"a, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg1.getTextOffset()) + 1).check("a, b, c", new String[]{"a, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg1.getTextOffset()) - 3).assertNotFound(); // ^P before arglist gives nothing

    PsiElement arg2 = marks.get("<arg2>");
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg2.getTextOffset())).check("a, b, c", new String[]{"b, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg2.getTextOffset()) + 1).check("a, b, c", new String[]{"b, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg2.getTextOffset()) + 2).check("a, b, c", new String[]{"c"}); // one too far after arg2, and we came to arg3

    PsiElement arg3 = marks.get("<arg3>");
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg3.getTextOffset())).check("a, b, c", new String[]{"c"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg3.getTextOffset()) + 1).check("a, b, c", new String[]{"c"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg3.getTextOffset()) - 1).check("a, b, c", new String[]{"c"}); // space before arg goes to that arg
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg3.getTextOffset()) + 2).check("a, b, c", ArrayUtil.EMPTY_STRING_ARRAY); // ^P on a ")" gives nothing
  }

  @Test
  public void testStarredFunction() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(4);

    PsiElement arg1 = marks.get("<arg1>");
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg1.getTextOffset())).check("a, b, *c", new String[]{"a, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg1.getTextOffset()) + 1).check("a, b, *c", new String[]{"a, "});

    PsiElement arg2 = marks.get("<arg2>");
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg2.getTextOffset())).check("a, b, *c", new String[]{"b, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg2.getTextOffset()) + 1).check("a, b, *c", new String[]{"b, "});

    PsiElement arg3 = marks.get("<arg3>");
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg3.getTextOffset())).check("a, b, *c", new String[]{"*c"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg3.getTextOffset()) + 1).check("a, b, *c", new String[]{"*c"});

    PsiElement arg4 = marks.get("<arg4>");
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg4.getTextOffset())).check("a, b, *c", new String[]{"*c"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg4.getTextOffset()) + 1).check("a, b, *c", new String[]{"*c"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg4.getTextOffset()) + 2).check("a, b, *c", new String[]{"*c"}); // sticks to *arg
  }

  @Test
  public void testKwdFunction() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(5);

    PsiElement arg1 = marks.get("<arg1>");
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg1.getTextOffset())).check("a, b, **c", new String[]{"a, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg1.getTextOffset()) + 1).check("a, b, **c", new String[]{"a, "});

    PsiElement arg2 = marks.get("<arg2>");
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg2.getTextOffset())).check("a, b, **c", new String[]{"b, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg2.getTextOffset()) + 1).check("a, b, **c", new String[]{"b, "});

    PsiElement arg3 = marks.get("<arg3>");
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg3.getTextOffset())).check("a, b, **c", new String[]{"**c"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg3.getTextOffset()) + 1).check("a, b, **c", new String[]{"**c"});

    PsiElement arg4 = marks.get("<arg4>");
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg4.getTextOffset())).check("a, b, **c", new String[]{"**c"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg4.getTextOffset()) + 1).check("a, b, **c", new String[]{"**c"});

    PsiElement arg5 = marks.get("<arg5>");
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> arg5.getTextOffset())).check("a, b, **c", new String[]{"**c"});
  }

  @Test
  public void testKwdOutOfOrder() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(4);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, b, **c", new String[]{"**c"});

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a, b, **c", new String[]{"b, "});

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("a, b, **c", new String[]{"a, "});

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, b, **c", new String[]{"**c"});
  }

  @Test
  public void testStarArg() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(3);

    //feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, b, c", new String[]{"a, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a, b, c", new String[]{"b, ", "c"});
    //feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2a>").getTextOffset())).check("a, b, c", new String[]{"b, ","c"});
  }

  @Test
  public void testKwdArg() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(3);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, b, c", new String[]{"a, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a, b, c", new String[]{"b, ", "c"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2a>").getTextOffset())).check("a, b, c", new String[]{"b, ", "c"});
  }

  @Test
  public void testKwdArgInClass() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(1);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("**kw", new String[]{"**kw"});
  }

  @Test
  public void testKwdArgOutOfOrder() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(3);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, b, c", new String[]{"b, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a, b, c", new String[]{"a, ", "c"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2a>").getTextOffset())).check("a, b, c", new String[]{"a, ", "c"});
  }

  @Test
  public void testStarredAndKwdFunction() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(6);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, b, *c, **d", new String[]{"a, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a, b, *c, **d", new String[]{"b, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("a, b, *c, **d", new String[]{"*c, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("a, b, *c, **d", new String[]{"*c, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg5>").getTextOffset())).check("a, b, *c, **d", new String[]{"**d"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg6>").getTextOffset())).check("a, b, *c, **d", new String[]{"**d"});
  }

  @Test
  public void testNestedArg() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(4);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, (b, c), d", new String[]{"a, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a, (b, c), d", new String[]{"b, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("a, (b, c), d", new String[]{"c"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("a, (b, c), d", new String[]{"d"});

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset()) - 2).check("a, (b, c), d",
                                                              ArrayUtil.EMPTY_STRING_ARRAY); // before nested tuple: no arg matches
  }

  @Test
  public void testDoubleNestedArg() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(5);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, (b, (c, d)), e", new String[]{"a, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a, (b, (c, d)), e", new String[]{"b, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("a, (b, (c, d)), e", new String[]{"c, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("a, (b, (c, d)), e", new String[]{"d"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg5>").getTextOffset())).check("a, (b, (c, d)), e", new String[]{"e"});
  }

  @Test
  public void testNestedMultiArg() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(3);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, (b, c), d", new String[]{"a, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg23>").getTextOffset())).check("a, (b, c), d", new String[]{"b, ", "c"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("a, (b, c), d", new String[]{"d"});
  }

  @Test
  public void testStarredParam() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(2);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, b, c", new String[]{"a, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg23>").getTextOffset())).check("a, b, c", new String[]{"b, ", "c"});
  }

  @Test
  public void testStarredParamAndArg() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(4);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, b, *c", new String[]{"a, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a, b, *c", new String[]{"b, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("a, b, *c", new String[]{"*c"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("a, b, *c", new String[]{"*c"});
  }

  @Test
  public void testSimpleMethod() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(1);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a", new String[]{"a"});
  }

  @Test
  public void testSimpleClassFunction() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(2);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("self: A, a", new String[]{"self: A, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("self: A, a", new String[]{"a"});
  }

  @Test
  public void testReassignedFunction() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(2);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, b", new String[]{"a, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a, b", new String[]{"b"});
  }

  @Test
  public void testReassignedInstanceMethod() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(3);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, b, c", new String[]{"a, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a, b, c", new String[]{"b, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("a, b, c", new String[]{"c"});
  }

  @Test
  public void testReassignedClassInit() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(2);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, b", new String[]{"a, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a, b", new String[]{"b"});
  }

  @Test
  public void testInheritedClassInit() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(2);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, b", new String[]{"a, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a, b", new String[]{"b"});
  }

  @Test
  public void testRedefinedNewConstructorCall() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(2);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, b", new String[]{"a, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a, b", new String[]{"b"});
  }

  @Test
  public void testRedefinedNewDirectCall() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(3);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("cls: type[A], a, b", new String[]{"cls: type[A], "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("cls: type[A], a, b", new String[]{"a, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("cls: type[A], a, b", new String[]{"b"});
  }

  @Test
  public void testIgnoreNewInOldStyleClass() {
    paramInfo.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> {
      Map<String, PsiElement> marks = paramInfo.get().loadTest(1);

      paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("one", new String[]{"one"});
    });
  }

  @Test
  public void testBoundMethodSimple() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(2);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, b", new String[]{"a, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a, b", new String[]{"b"});
  }

  @Test
  public void testBoundMethodReassigned() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(2);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, b", new String[]{"a, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a, b", new String[]{"b"});
  }

  // PY-53671
  @Test
  public void testUnboundMethodReassignedAndImportedWithQualifiedImport() {
    Map<String, PsiElement> marks = paramInfo.get().loadMultiFileTest(1);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg>").getTextOffset())).check("self: C, param", new String[]{"self: C, "},
                                                         ArrayUtil.EMPTY_STRING_ARRAY);
  }

  // PY-53671
  @Test
  public void testBoundMethodReassignedAndImportedWithQualifiedImport() {
    Map<String, PsiElement> marks = paramInfo.get().loadMultiFileTest(1);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg>").getTextOffset())).check("param", new String[]{"param"});
  }

  @Test
  public void testConstructorFactory() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(1);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg>").getTextOffset())).check("color", new String[]{"color"});
  }

  @Test
  public void testBoundMethodStatic() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(2);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, b", new String[]{"a, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a, b", new String[]{"b"});
  }

  @Test
  public void testSimpleLambda() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(1);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("x", new String[]{"x"});
  }

  @Test
  public void testReassignedLambda() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(2);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("x, y", new String[]{"x, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("x, y", new String[]{"y"});
  }

  @Test
  public void testLambdaVariousArgs() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(4);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("x, y=1, *args, **kwargs", new String[]{"x, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("x, y=1, *args, **kwargs", new String[]{"y=1, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("x, y=1, *args, **kwargs", new String[]{"*args, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("x, y=1, *args, **kwargs", new String[]{"**kwargs"});
  }

  @Test
  public void testTupleAndNamedArg1() {
    // PY-1268
    Map<String, PsiElement> marks = paramInfo.get().loadTest(2);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg_c>").getTextOffset())).check("a, b, c", new String[]{"c"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg_star>").getTextOffset())).check("a, b, c", new String[]{"a, ", "b, "});
  }

  @Test
  public void testTupleParam() {
    // PY-3817
    Map<String, PsiElement> marks = paramInfo.get().loadTest(1);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg>").getTextOffset())).check("a, b", new String[]{"a, "});
  }

  @Test
  public void testTupleAndNamedArg2() {
    // PY-1268
    Map<String, PsiElement> marks = paramInfo.get().loadTest(2);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg_star>").getTextOffset())).check("a, b, c", new String[]{"a, ", "b, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg_c>").getTextOffset())).check("a, b, c", new String[]{"c"});
  }

  @Test
  public void testTupleArgPlainParam() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(1);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg>").getTextOffset())).check("a, b, c", new String[]{"b, "});
  }

  @Test
  public void testStaticmethod() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(2);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, b", new String[]{"a, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a, b", new String[]{"b"});
  }

  @Test
  public void testPartialSimple() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(1);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, b, c", new String[]{"c"});
  }

  @Test
  public void testPartialWithList() { // PY-3383
    Map<String, PsiElement> marks = paramInfo.get().loadTest(2);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, b, c, **kwargs", new String[]{"b, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a, b, c, **kwargs", new String[]{"c, "});
  }

  @Test
  public void testPartialNamed() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(2);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, b, c: int = 1, d: int = 2, e: int = 3", new String[]{"d: int = 2, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a, b, c: int = 1, d: int = 2, e: int = 3",
                                                          new String[]{"e: int = 3"}); // no logical next
  }

  @Test
  public void testPy3kPastTupleArg() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(4);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("*arg, a: int = 1, b: int = 2", new String[]{"*arg, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("*arg, a: int = 1, b: int = 2", new String[]{"*arg, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("*arg, a: int = 1, b: int = 2", new String[]{"b: int = 2"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("*arg, a: int = 1, b: int = 2", new String[]{"a: int = 1, "});
  }

  @Test
  public void testNoArgs() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(1);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, b, c", new String[]{"a, "});
  }

  @Test
  public void testNoArgsException() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(1);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("<no parameters>", ArrayUtilRt.EMPTY_STRING_ARRAY,
                                                          new String[]{"<no parameters>"});
  }

  @Test
  public void testMultilineStringDefault() {
    final int offset = ReadAction.computeBlocking(paramInfo.get().loadTest(1).get("<arg2>")::getTextOffset);
    paramInfo.get().feignCtrlP(offset).check("length: int = 12, allowed_chars: str = 'abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789'",
                             new String[]{"allowed_chars: str = 'abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789'"},
                             ArrayUtilRt.EMPTY_STRING_ARRAY);
  }

  // PY-22005
  @Test
  public void testWithSpecifiedType() {
    final int offset = ReadAction.computeBlocking(paramInfo.get().loadTest(1).get("<arg1>")::getTextOffset);
    final String expectedInfo = "a1: str, a2: str | None = None, a3: str | int | None = None, a4: Any | int, *args: int, **kwargs: int";

    paramInfo.get().feignCtrlP(offset).check(expectedInfo, new String[]{"a1: str, "});
  }

  // PY-23055
  @Test
  public void testWithoutTypeButWithNoneDefaultValue() {
    final int offset = ReadAction.computeBlocking(paramInfo.get().loadTest(1).get("<arg1>")::getTextOffset);
    final String expectedInfo = "b=None";

    paramInfo.get().feignCtrlP(offset).check(expectedInfo, new String[]{"b=None"});
  }

  // PY-22004
  @Test
  public void testMultiResolved() {
    final int offset = ReadAction.computeBlocking(paramInfo.get().loadTest(1).get("<arg2>")::getTextOffset);

    final List<String> texts = Arrays.asList("x", "x, y: str");
    final List<String[]> highlighted = Arrays.asList(ArrayUtilRt.EMPTY_STRING_ARRAY, new String[]{"y: str"});
    final List<String[]> disabled = Arrays.asList(ArrayUtilRt.EMPTY_STRING_ARRAY, ArrayUtilRt.EMPTY_STRING_ARRAY);

    paramInfo.get().feignCtrlP(offset).check(texts, highlighted, disabled);
  }

  @Test
  public void testOverloadsInImportedClass() {
    final int offset = ReadAction.computeBlocking(paramInfo.get().loadMultiFileTest(1).get("<arg1>")::getTextOffset);

    final List<String> texts = Arrays.asList("a: str, b: str", "a: int, b: int");
    final List<String[]> highlighted = Arrays.asList(new String[]{"a: str, "}, new String[]{"a: int, "});
    final List<String[]> disabled = Arrays.asList(ArrayUtilRt.EMPTY_STRING_ARRAY, ArrayUtilRt.EMPTY_STRING_ARRAY);

    paramInfo.get().feignCtrlP(offset).check(texts, highlighted, disabled);
  }

  @Test
  public void testOverloadsInImportedModule() {
    final int offset = ReadAction.computeBlocking(paramInfo.get().loadMultiFileTest(1).get("<arg1>")::getTextOffset);

    final List<String> texts = Arrays.asList("a: str, b: str", "a: int, b: int");
    final List<String[]> highlighted = Arrays.asList(new String[]{"a: str, "}, new String[]{"a: int, "});

    paramInfo.get().feignCtrlP(offset).check(texts, highlighted, Arrays.asList(ArrayUtilRt.EMPTY_STRING_ARRAY, ArrayUtilRt.EMPTY_STRING_ARRAY));
  }

  @Test
  public void testOverloadsWithDifferentNumberOfArgumentsInImportedClass() {
    final int offset = ReadAction.computeBlocking(paramInfo.get().loadMultiFileTest(1).get("<arg1>")::getTextOffset);

    final List<String> texts = Arrays.asList("a: str, b: str", "a: int");
    final List<String[]> highlighted = Arrays.asList(new String[]{"a: str, "}, new String[]{"a: int"});
    final List<String[]> disabled = Arrays.asList(ArrayUtilRt.EMPTY_STRING_ARRAY, ArrayUtilRt.EMPTY_STRING_ARRAY);

    paramInfo.get().feignCtrlP(offset).check(texts, highlighted, disabled);
  }

  @Test
  public void testOverloadsWithDifferentNumberOfArgumentsInImportedModule() {
    final int offset = ReadAction.computeBlocking(paramInfo.get().loadMultiFileTest(1).get("<arg1>")::getTextOffset);

    final List<String> texts = Arrays.asList("a: str, b: str", "a: int");
    final List<String[]> highlighted = Arrays.asList(new String[]{"a: str, "}, new String[]{"a: int"});

    paramInfo.get().feignCtrlP(offset).check(texts, highlighted, Arrays.asList(ArrayUtilRt.EMPTY_STRING_ARRAY, ArrayUtilRt.EMPTY_STRING_ARRAY));
  }

  // PY-22971
  @Test
  public void testTopLevelOverloadsAndImplementation() {
    final int offset = ReadAction.computeBlocking(paramInfo.get().loadTest(1).get("<arg1>")::getTextOffset);

    final List<String> texts = Arrays.asList("value: None", "value: int", "value: str");
    final List<String[]> highlighted = Arrays.asList(new String[]{"value: None"}, new String[]{"value: int"}, new String[]{"value: str"});

    paramInfo.get().feignCtrlP(offset).check(texts, highlighted, Arrays.asList(ArrayUtilRt.EMPTY_STRING_ARRAY, ArrayUtilRt.EMPTY_STRING_ARRAY,
                                                               ArrayUtilRt.EMPTY_STRING_ARRAY));
  }

  // PY-22971
  @Test
  public void testOverloadsAndImplementationInClass() {
    final int offset = ReadAction.computeBlocking(paramInfo.get().loadTest(1).get("<arg1>")::getTextOffset);

    final List<String> texts = Arrays.asList("value: None", "value: int", "value: str");
    final List<String[]> highlighted = Arrays.asList(new String[]{"value: None"}, new String[]{"value: int"}, new String[]{"value: str"});
    final List<String[]> disabled =
      Arrays.asList(ArrayUtilRt.EMPTY_STRING_ARRAY, ArrayUtilRt.EMPTY_STRING_ARRAY, ArrayUtilRt.EMPTY_STRING_ARRAY);

    paramInfo.get().feignCtrlP(offset).check(texts, highlighted, disabled);
  }

  // PY-22971
  @Test
  public void testOverloadsAndImplementationInImportedModule() {
    final int offset = ReadAction.computeBlocking(paramInfo.get().loadMultiFileTest(1).get("<arg1>")::getTextOffset);

    final List<String> texts = Arrays.asList("value: None", "value: int", "value: str");
    final List<String[]> highlighted = Arrays.asList(new String[]{"value: None"}, new String[]{"value: int"}, new String[]{"value: str"});

    paramInfo.get().feignCtrlP(offset).check(texts, highlighted, Arrays.asList(ArrayUtilRt.EMPTY_STRING_ARRAY, ArrayUtilRt.EMPTY_STRING_ARRAY,
                                                               ArrayUtilRt.EMPTY_STRING_ARRAY));
  }

  // PY-22971
  @Test
  public void testOverloadsAndImplementationInImportedClass() {
    final int offset = ReadAction.computeBlocking(paramInfo.get().loadMultiFileTest(1).get("<arg1>")::getTextOffset);

    final List<String> texts = Arrays.asList("value: None", "value: int", "value: str");
    final List<String[]> highlighted = Arrays.asList(new String[]{"value: None"}, new String[]{"value: int"}, new String[]{"value: str"});
    final List<String[]> disabled =
      Arrays.asList(ArrayUtilRt.EMPTY_STRING_ARRAY, ArrayUtilRt.EMPTY_STRING_ARRAY, ArrayUtilRt.EMPTY_STRING_ARRAY);

    paramInfo.get().feignCtrlP(offset).check(texts, highlighted, disabled);
  }

  // PY-23625
  @Test
  public void testEscapingInDefaultValue() {
    final int offset = ReadAction.computeBlocking(paramInfo.get().loadTest(1).get("<arg1>")::getTextOffset);

    paramInfo.get().feignCtrlP(offset).check("p: str = \"\\n\", t: str = \"\\t\", r: str = \"\\r\"", new String[]{"p: str = \"\\n\", "});
  }

  @Test
  public void testJustTypingCallable() {
    final int offset = ReadAction.computeBlocking(paramInfo.get().loadTest(1).get("<arg1>")::getTextOffset);

    paramInfo.get().feignCtrlP(offset).check(Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
  }

  @Test
  public void testTypingCallableWithUnknownParameters() {
    final int offset = ReadAction.computeBlocking(paramInfo.get().loadTest(1).get("<arg1>")::getTextOffset);

    paramInfo.get().feignCtrlP(offset).check(Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
  }

  @Test
  public void testTypingCallableWithKnownParameters() {
    final int offset = ReadAction.computeBlocking(paramInfo.get().loadTest(1).get("<arg1>")::getTextOffset);

    final List<String> texts = Collections.singletonList("__p0: int, __p1: str");
    final List<String[]> highlighted = Collections.singletonList(new String[]{"__p0: int, "});

    paramInfo.get().feignCtrlP(offset).check(texts, highlighted, Collections.singletonList(ArrayUtilRt.EMPTY_STRING_ARRAY));
  }

  // PY-22249, PY-45473
  @Test
  public void testInitializingCollectionsNamedTuple() {
    final Map<String, PsiElement> test = paramInfo.get().loadTest(3);

    for (int offset : StreamEx.of(test.values()).map(e -> ReadAction.computeBlocking(e::getTextOffset))) {
      final List<String> texts = Collections.singletonList("bar, baz");
      final List<String[]> highlighted = Collections.singletonList(new String[]{"bar, "});

      paramInfo.get().feignCtrlP(offset).check(texts, highlighted, Collections.singletonList(ArrayUtilRt.EMPTY_STRING_ARRAY));
    }
  }

  // PY-33140
  @Test
  public void testInitializingTypingNamedTuple() {
    final Map<String, PsiElement> test = paramInfo.get().loadTest(8);

    for (int offset : StreamEx.of(1, 2, 3, 4, 8).map(number -> ReadAction.computeBlocking(test.get("<arg" + number + ">")::getTextOffset))) {
      final List<String> texts = Collections.singletonList("bar: int, baz: str");
      final List<String[]> highlighted = Collections.singletonList(new String[]{"bar: int, "});

      paramInfo.get().feignCtrlP(offset).check(texts, highlighted, Collections.singletonList(ArrayUtilRt.EMPTY_STRING_ARRAY));
    }

    final List<String> texts1 = Collections.singletonList("bar: int, baz: str, foo: int");
    final List<String[]> highlighted1 = Collections.singletonList(new String[]{"bar: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg5>").getTextOffset())).check(texts1, highlighted1, Collections.singletonList(ArrayUtilRt.EMPTY_STRING_ARRAY));

    final List<String> texts2 = Collections.singletonList("names: list[str], ages: list[int]");
    final List<String[]> highlighted2 = Collections.singletonList(new String[]{"names: list[str], "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg6>").getTextOffset())).check(texts2, highlighted2, Collections.singletonList(ArrayUtilRt.EMPTY_STRING_ARRAY));

    final List<String> texts3 = Collections.singletonList("bar: int, baz: str = \"\"");
    final List<String[]> highlighted3 = Collections.singletonList(new String[]{"bar: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg7>").getTextOffset())).check(texts3, highlighted3, Collections.singletonList(ArrayUtilRt.EMPTY_STRING_ARRAY));
  }

  // PY-24930
  @Test
  public void testCallOperator() {
    for (int offset : StreamEx.of(paramInfo.get().loadTest(2).values()).map(e -> ReadAction.computeBlocking(e::getTextOffset))) {
      paramInfo.get().feignCtrlP(offset).check("arg: int", new String[]{"arg: int"});
    }
  }

  // PY-27148
  @Test
  public void testCollectionsNamedTupleReplace() {
    final Map<String, PsiElement> test = paramInfo.get().loadTest(4);

    for (int offset : StreamEx.of("<arg1>", "<arg2>").map(test::get).map(e -> ReadAction.computeBlocking(e::getTextOffset))) {
      paramInfo.get().feignCtrlP(offset).check("*, bar=..., baz=...", ArrayUtilRt.EMPTY_STRING_ARRAY);
    }

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg3>").getTextOffset())).check("self: MyTup1, *, bar=..., baz=...", ArrayUtilRt.EMPTY_STRING_ARRAY);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg4>").getTextOffset())).check("self: MyTup2, *, bar=..., baz=...", ArrayUtilRt.EMPTY_STRING_ARRAY);
  }

  // PY-27148
  @Test
  public void testTypingNamedTupleReplace() {
    final Map<String, PsiElement> test = paramInfo.get().loadTest(4);

    for (int offset : StreamEx.of("<arg1>", "<arg2>").map(test::get).map(e -> ReadAction.computeBlocking(e::getTextOffset))) {
      paramInfo.get().feignCtrlP(offset).check("*, bar: int = ..., baz: str = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
    }

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg3>").getTextOffset())).check("self: MyTup1, *, bar: int = ..., baz: str = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg4>").getTextOffset())).check("self: MyTup2, *, bar: int = ..., baz: str = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
  }

  // PY-26582
  @Test
  public void testStructuralType() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(1);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("p1, p2: int", new String[]{"p1, "});
  }

  // PY-27398
  @Test
  public void testInitializingDataclass() {
    final Map<String, PsiElement> marks = paramInfo.get().loadMultiFileTest(11);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("x: int, y: str, z: float | int = 0.0", new String[]{"x: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("x: int, y: str, z: float | int = 0.0", new String[]{"x: int, "});

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("<no parameters>", ArrayUtilRt.EMPTY_STRING_ARRAY,
                                                          new String[]{"<no parameters>"});

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("x: int", new String[]{"x: int"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg5>").getTextOffset())).check("b: int", new String[]{"b: int"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg6>").getTextOffset())).check("b: int", new String[]{"b: int"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg7>").getTextOffset())).check("a: int, b: int", new String[]{"a: int, "});

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg8>").getTextOffset())).check("a: int, b: int, d: int = ..., e: int = ...", new String[]{"a: int, "});

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg9>").getTextOffset())).check("x: int, y: str, z: float | int = 0.0", new String[]{"x: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg10>").getTextOffset())).check(Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg11>").getTextOffset())).check("baz: str", new String[]{"baz: str"});
  }

  // PY-28506
  @Test
  public void testInitializingDataclassHierarchy() {
    final Map<String, PsiElement> marks = paramInfo.get().loadMultiFileTest(4);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a: int, b: str", new String[]{"a: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a: int, b: str", new String[]{"a: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("a: int", new String[]{"a: int"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("<no parameters>", ArrayUtilRt.EMPTY_STRING_ARRAY,
                                                          new String[]{"<no parameters>"});
  }

  // PY-28506
  @Test
  public void testInitializingDataclassMixedHierarchy() {
    final Map<String, PsiElement> marks = paramInfo.get().loadMultiFileTest(5);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a: int", new String[]{"a: int"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("b: str", new String[]{"b: str"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("b: str", new String[]{"b: str"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("<no parameters>", ArrayUtilRt.EMPTY_STRING_ARRAY,
                                                          new String[]{"<no parameters>"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg5>").getTextOffset())).check("x: int, z: str", new String[]{"x: int, "});
  }

  // PY-28506, PY-31762, PY-35548
  @Test
  public void testInitializingDataclassOverridingField() {
    final Map<String, PsiElement> marks = paramInfo.get().loadMultiFileTest(2);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("x: int = 15, y: int = 0, z: int = 10", new String[]{"x: int = 15, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a: int", new String[]{"a: int"});
  }

  // PY-26354
  @Test
  public void testInitializingAttrsUsingPep526() {
    paramInfo.get().runWithAdditionalClassEntryInSdkRoots(
      "packages",
      () -> {
        final Map<String, PsiElement> marks = paramInfo.get().loadTest(9);

        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("x: int, y: str, z: float | int = 0.0", new String[]{"x: int, "});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("x: int, y: str, z: float | int = 0.0", new String[]{"x: int, "});

        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("<no parameters>", ArrayUtilRt.EMPTY_STRING_ARRAY,
                                                              new String[]{"<no parameters>"});

        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("x: int", new String[]{"x: int"});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg5>").getTextOffset())).check("b: int", new String[]{"b: int"});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg6>").getTextOffset())).check("x: int, y: str = \"0\"", new String[]{"x: int, "});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg7>").getTextOffset())).check("x: int", new String[]{"x: int"});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg8>").getTextOffset())).check("baz: str", new String[]{"baz: str"});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg9>").getTextOffset())).check("bar: str", new String[]{"bar: str"});
      }
    );
  }

  // PY-26354
  @Test
  public void testInitializingAttrs() {
    paramInfo.get().runWithAdditionalClassEntryInSdkRoots(
      "packages",
      () -> {
        final Map<String, PsiElement> marks = paramInfo.get().loadTest(8);

        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("x, y, z: int = ...", new String[]{"x, "});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("x, y, z: int = ...", new String[]{"x, "});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("x, z: int = ...", new String[]{"x, "});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("x, y, z: list = ...", new String[]{"x, "});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg5>").getTextOffset())).check("x, y: int = ...", new String[]{"x, "});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg6>").getTextOffset())).check("x, y: str = ...", new String[]{"x, "});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg7>").getTextOffset())).check("x: UnsafeUnion[int, Unknown] = ...", new String[]{"x: UnsafeUnion[int, Unknown] = ..."});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg8>").getTextOffset())).check("x, y, z: list = ...", new String[]{"x, "});
      }
    );
  }

  // PY-31762
  @Test
  public void testInitializingAttrsHierarchy() {
    // same as for std dataclasses + overriding

    paramInfo.get().runWithAdditionalClassEntryInSdkRoots(
      "packages",
      () -> {
        final Map<String, PsiElement> marks = paramInfo.get().loadTest(6);

        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a: int, b: str", new String[]{"a: int, "});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a: int, b: str", new String[]{"a: int, "});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("a: int", new String[]{"a: int"});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("<no parameters>", ArrayUtilRt.EMPTY_STRING_ARRAY,
                                                              new String[]{"<no parameters>"});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg5>").getTextOffset())).check("y: int = 0, z: int = 10, x: int = 15", new String[]{"y: int = 0, "});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg6>").getTextOffset())).check("type: int = ..., locations: str = ...", new String[]{"type: int = ..., "});
      }
    );
  }

  // PY-31762
  @Test
  public void testInitializingAttrsMixedHierarchy() {
    // same as for std dataclasses

    paramInfo.get().runWithAdditionalClassEntryInSdkRoots(
      "packages",
      () -> {
        final Map<String, PsiElement> marks = paramInfo.get().loadTest(5);

        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a: int", new String[]{"a: int"});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("b: str", new String[]{"b: str"});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("b: str", new String[]{"b: str"});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("<no parameters>", ArrayUtilRt.EMPTY_STRING_ARRAY,
                                                              new String[]{"<no parameters>"});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg5>").getTextOffset())).check("x: int, z: str", new String[]{"x: int, "});
      }
    );
  }

  // PY-34374
  @Test
  public void testInitializingAttrsKwOnlyOnClass() {
    paramInfo.get().runWithAdditionalClassEntryInSdkRoots(
      "packages",
      () -> {
        final Map<String, PsiElement> marks = paramInfo.get().loadTest(5);

        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("*, a: int", new String[]{"*, a: int"});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("*, a: int, b: int", new String[]{"*, a: int"});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("*, a: int, b: int = ...", new String[]{"*, a: int"});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("*, a: int = ..., b: int", new String[]{"*, a: int"});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg5>").getTextOffset())).check("*, a: int = ..., b: int = ...", new String[]{"*, a: int"});
      }
    );
  }

  // PY-34374
  @Test
  public void testInitializingAttrsKwOnlyOnBaseClass() {
    paramInfo.get().runWithAdditionalClassEntryInSdkRoots(
      "packages",
      () -> {
        final Map<String, PsiElement> marks = paramInfo.get().loadTest(4);

        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("b: int, *, a: int", new String[]{"b: int, "});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("b: int = ..., *, a: int", new String[]{"b: int = ..., "});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("b: int, *, a: int = ...", new String[]{"b: int, "});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("b: int = ..., *, a: int = ...", new String[]{"b: int = ..., "});
      }
    );
  }

  // PY-34374
  @Test
  public void testInitializingAttrsKwOnlyOnDerivedClass() {
    paramInfo.get().runWithAdditionalClassEntryInSdkRoots(
      "packages",
      () -> {
        final Map<String, PsiElement> marks = paramInfo.get().loadTest(4);

        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("*, a: int, b: int", new String[]{"*, a: int"});
        // non-working case PY-39461
        //feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a: int, *, b: int = ...", new String[]{"a: int, "});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("*, a: int = ..., b: int", new String[]{"*, a: int"});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("*, a: int = ..., b: int = ...", new String[]{"*, a: int"});
      }
    );
  }

  // PY-34374
  @Test
  public void testInitializingAttrsKwOnlyOnClassOverridingHierarchy() {
    paramInfo.get().runWithAdditionalClassEntryInSdkRoots(
      "packages",
      () -> {
        final Map<String, PsiElement> marks = paramInfo.get().loadTest(3);

        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("*, a: int", new String[]{"*, a: int"});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a: int", new String[]{"a: int"});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("*, a: int", new String[]{"*, a: int"});
      }
    );
  }

  // PY-33189
  @Test
  public void testInitializingAttrsKwOnlyOnFields() {
    paramInfo.get().runWithAdditionalClassEntryInSdkRoots(
      "packages",
      () -> {
        final Map<String, PsiElement> marks = paramInfo.get().loadTest(5);

        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("b: int, *, a", new String[]{"b: int, "});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("b: int, *, a", new String[]{"b: int, "});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("a: int, *, b", new String[]{"a: int, "});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("*, a", ArrayUtil.EMPTY_STRING_ARRAY);
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg5>").getTextOffset())).check("a: int", new String[]{"a: int"});
      }
    );
  }

  // PY-59198
  @Test
  public void testInitializingAttrsFieldAlias() {
    paramInfo.get().runWithAdditionalClassEntryInSdkRoots(
      "packages",
      () -> {
        final Map<String, PsiElement> marks = paramInfo.get().loadTest(2);

        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("foo, bar, baz", new String[]{"foo, "});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("foo, bar, baz", new String[]{"foo, "});
      }
    );
  }

  // PY-28957
  @Test
  public void testDataclassesReplace() {
    final Map<String, PsiElement> marks = paramInfo.get().loadMultiFileTest(4);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("obj: A, *, a: int = ..., b: str = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("obj: B, *, a: int = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("obj: C, *, a: int = ..., b: str = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("obj: _DataclassT ≤: DataclassInstance, /, **changes", new String[]{"**changes"});
  }

  // PY-28506
  @Test
  public void testDataclassesHierarchyReplace() {
    final Map<String, PsiElement> marks = paramInfo.get().loadMultiFileTest(5);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("obj: B1, *, a: int = ..., b: str = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("obj: B2, *, a: int = ..., b: str = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("obj: B3, *, a: int = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("obj: _DataclassT ≤: DataclassInstance, /, **changes", new String[]{"**changes"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg5>").getTextOffset())).check("obj: B5, *, x: int = ..., y: int = ..., z: int = ...",
                                                          ArrayUtilRt.EMPTY_STRING_ARRAY);
  }

  // PY-28506
  @Test
  public void testDataclassesMixedHierarchyReplace() {
    final Map<String, PsiElement> marks = paramInfo.get().loadMultiFileTest(5);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("obj: B1, *, a: int = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("obj: B2, *, b: str = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("obj: _DataclassT ≤: DataclassInstance, /, **changes", new String[]{"**changes"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("obj: _DataclassT ≤: DataclassInstance, /, **changes", new String[]{"**changes"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg5>").getTextOffset())).check("obj: C5, *, x: int = ..., z: str = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
  }

  // PY-26354
  @Test
  public void testAttrsReplace() {
    paramInfo.get().runWithAdditionalClassEntryInSdkRoots(
      "packages",
      () -> {
        final Map<String, PsiElement> marks = paramInfo.get().loadTest(10);

        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("inst: A, *, a: int = ..., b: str = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("inst: A, *, a: int = ..., b: str = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("inst: B, *, a: int = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("inst: B, *, a: int = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg5>").getTextOffset())).check("inst: _T, **changes", new String[]{"**changes"});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg6>").getTextOffset())).check("inst: _T, **changes", new String[]{"**changes"});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg7>").getTextOffset())).check("inst: D, *, a: int = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg8>").getTextOffset())).check("inst: D, *, a: int = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg9>").getTextOffset())).check("inst: E, *, a: int = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg10>").getTextOffset())).check("inst: E, *, a: int = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
      }
    );
  }

  // PY-31762
  @Test
  public void testAttrsHierarchyReplace() {
    // same as for std dataclasses except overridding

    paramInfo.get().runWithAdditionalClassEntryInSdkRoots(
      "packages",
      () -> {
        final Map<String, PsiElement> marks = paramInfo.get().loadTest(5);

        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("inst: B1, *, a: int = ..., b: str = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("inst: B2, *, a: int = ..., b: str = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("inst: B3, *, a: int = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("inst: _T, **changes", new String[]{"**changes"});

        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg5>").getTextOffset())).check("inst: B5, *, y: int = ..., z: int = ..., x: int = ...",
                                                              ArrayUtilRt.EMPTY_STRING_ARRAY);
      }
    );
  }

  // PY-31762
  @Test
  public void testAttrsMixedHierarchyReplace() {
    // same as for std dataclasses

    paramInfo.get().runWithAdditionalClassEntryInSdkRoots(
      "packages",
      () -> {
        final Map<String, PsiElement> marks = paramInfo.get().loadTest(5);

        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("inst: B1, *, a: int = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("inst: B2, *, b: str = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("inst: _T, **changes", new String[]{"**changes"});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("inst: _T, **changes", new String[]{"**changes"});
        paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg5>").getTextOffset())).check("inst: C5, *, x: int = ..., z: str = ...", ArrayUtilRt.EMPTY_STRING_ARRAY);
      }
    );
  }

  // PY-47532
  @Test
  public void testAttrDataclassDecoratorAliases() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(11);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("x: int, y: str", new String[]{"x: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("x: int, y: str", new String[]{"x: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("x: int, y: str", new String[]{"x: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("x: int, y: str", new String[]{"x: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg5>").getTextOffset())).check("x: int, y: str", new String[]{"x: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg6>").getTextOffset())).check("x: int, y: str", new String[]{"x: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg7>").getTextOffset())).check("x: int, y: str", new String[]{"x: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg8>").getTextOffset())).check("x: int, y: str", new String[]{"x: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg9>").getTextOffset())).check("x: int, y: str", new String[]{"x: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg10>").getTextOffset())).check("x: int, y: str", new String[]{"x: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg11>").getTextOffset())).check("x, y", new String[]{"x, "});
  }

  // EA-102450
  @Test
  public void testKeywordOnlyWithFilledPositional() {
    final Map<String, PsiElement> test = paramInfo.get().loadTest(4);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg1>").getTextOffset())).check("*, kw1, kw2", ArrayUtilRt.EMPTY_STRING_ARRAY);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg2>").getTextOffset())).check("*, kw1, kw2", ArrayUtilRt.EMPTY_STRING_ARRAY);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg3>").getTextOffset())).check("*, kw1, kw2", new String[]{"kw1, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg4>").getTextOffset())).check("*, kw1, kw2", new String[]{"kw2"});
  }

  // PY-28127 PY-31424
  @Test
  public void testInitializingTypeVar() {
    final int offset = ReadAction.computeBlocking(paramInfo.get().loadTest(1).get("<arg1>")::getTextOffset);

    paramInfo.get().feignCtrlP(offset).check(Arrays.asList(
                               "name: str, *constraints, bound: Any | None = None, contravariant: bool = False, covariant: bool = False, infer_variance: bool = False, default=..."),
                             Arrays.asList(new String[]{"name: str, "}, new String[]{"name: str, "}),
                             Arrays.asList(ArrayUtilRt.EMPTY_STRING_ARRAY, ArrayUtilRt.EMPTY_STRING_ARRAY));
  }

  // PY-36008
  @Test
  public void testInitializingTypedDictBasedType() {
    final Map<String, PsiElement> test = paramInfo.get().loadTest(2);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg1>").getTextOffset())).check("*, name: str, year: int",
                                                         ArrayUtilRt.EMPTY_STRING_ARRAY,
                                                         ArrayUtilRt.EMPTY_STRING_ARRAY);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg2>").getTextOffset())).check("<no parameters>",
                                                         ArrayUtilRt.EMPTY_STRING_ARRAY,
                                                         new String[]{"<no parameters>"});
  }

  // PY-36008
  @Test
  public void testInitializingTypedDictBasedTypeWithTotal() {
    final Map<String, PsiElement> test = paramInfo.get().loadTest(2);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg1>").getTextOffset())).check("*, name: str = ..., year: int = ...",
                                                         ArrayUtilRt.EMPTY_STRING_ARRAY,
                                                         ArrayUtilRt.EMPTY_STRING_ARRAY);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg2>").getTextOffset())).check("*, name: str, year: int",
                                                         ArrayUtilRt.EMPTY_STRING_ARRAY,
                                                         ArrayUtilRt.EMPTY_STRING_ARRAY);
  }

  // PY-36008
  @Test
  public void testInitializingInheritedTypedDictType() {
    final Map<String, PsiElement> test = paramInfo.get().loadTest(2);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg1>").getTextOffset())).check("*, name: str, year: int, based_on: str = ...",
                                                         ArrayUtilRt.EMPTY_STRING_ARRAY,
                                                         ArrayUtilRt.EMPTY_STRING_ARRAY);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg2>").getTextOffset())).check("*, name: str, year: int, based_on: str = ..., rating: float | int",
                                                         ArrayUtilRt.EMPTY_STRING_ARRAY,
                                                         ArrayUtilRt.EMPTY_STRING_ARRAY);
  }

  // PY-36008
  @Test
  public void testDefiningTypedDictTypeAlternativeSyntax() {
    final Map<String, PsiElement> test = paramInfo.get().loadTest(1);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg1>").getTextOffset())).check("typename: str, fields: dict[str, type], *, /, total: bool = True, closed: bool = False, extra_items: type = None",
                                                         new String[]{"typename: str, "},
                                                         ArrayUtilRt.EMPTY_STRING_ARRAY);
  }

  // PY-36008
  @Test
  public void testTypedDictGet() {
    final Map<String, PsiElement> test = paramInfo.get().loadTest(1);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg1>").getTextOffset())).check("key: str, default=None",
                                                         new String[]{"key: str, "},
                                                         ArrayUtilRt.EMPTY_STRING_ARRAY);
  }

  // PY-42205
  @Test
  public void testNonReferenceCallee() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(1);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("arg=None", new String[]{"arg=None"});
  }

  // PY-53611
  @Test
  public void testTypedDictWithRequiredAndNotRequiredKeys() {
    final Map<String, PsiElement> test = paramInfo.get().loadTest(2);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg1>").getTextOffset())).check("*, x: int, y: int = ...",
                                                         new String[]{"x: int, "},
                                                         ArrayUtilRt.EMPTY_STRING_ARRAY);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg2>").getTextOffset())).check("*, x: int, y: int = ...",
                                                         new String[]{"x: int, "},
                                                         ArrayUtilRt.EMPTY_STRING_ARRAY);
  }

  // PY-48338
  @Test
  public void testNotAnnotatedDecoratorPreservesParametersOfOriginalFunction() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(1);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("input_a: int, input_b: float | int",
                                                          new String[]{"input_a: int, "},
                                                          new String[]{""});
  }

  // PY-48338
  @Test
  public void testNotAnnotatedDecoratorRetainsParametersOfOriginalFunctionEvenIfItChangesItsSignature() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(1);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("input_a: int, input_b: float | int",
                                                          new String[]{"input_a: int, "},
                                                          new String[]{""});
  }

  // PY-48338
  @Test
  public void testAnnotatedDecoratorPreservesParametersOfOriginalFunctionWithParamSpec() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(1);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("input_a: int, input_b: float | int",
                                                          new String[]{"input_a: int, "},
                                                          new String[]{""});
  }

  // PY-48338
  @Test
  public void testAnnotatedDecoratorAddsParametersToOriginalFunctionWithConcatenate() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(1);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("__p0: str, input_a: int, input_b: float | int",
                                                          new String[]{"__p0: str, "},
                                                          new String[]{""});
  }

  // TODO add a test on annotated
  // PY-48338
  @Test
  public void testDecoratedDataClassParameters() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(1);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("bar: int",
                                                          new String[]{"bar: int"},
                                                          new String[]{""});
  }

  // PY-48338
  @Test
  public void testAnnotatedDecoratorReplacesParametersOfOriginalFunction() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(1);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("__p0: int",
                                                          new String[]{"__p0: int"},
                                                          new String[]{""});
  }

  // PY-46053
  @Test
  public void testLongTypeHintReplaceWithAnnotation() {
    final Map<String, PsiElement> test = paramInfo.get().loadTest(2);
    // Long non-current type hints should be replaced with shorter annotation
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg1>").getTextOffset())).check(
      "file: str | bytes | PathLike[str] | PathLike[bytes] | int, mode: OpenTextMode, buffering: int = ...",
      new String[]{"file: str | bytes | PathLike[str] | PathLike[bytes] | int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg2>").getTextOffset())).check(
      "file: _OpenFile, mode: Literal[\"w\", \"wt\", \"tw\", \"a\", \"at\", \"ta\", \"x\", \"xt\", \"tx\", \"r\", \"rt\", \"tr\", " +
      "\"U\"] = ..., buffering: int = ...",
      new String[]{
        "mode: Literal[\"w\", \"wt\", \"tw\", \"a\", \"at\", \"ta\", \"x\", \"xt\", \"tx\", \"r\", \"rt\", \"tr\", \"U\"] = ..., "});
  }

  // PY-46053
  @Test
  public void testLongTypeHintWithoutAnnotation() {
    final Map<String, PsiElement> test = paramInfo.get().loadTest(2);
    // Long non-current type hints without annotation should stay without changes
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg1>").getTextOffset())).check(
      "parameter: MyClassWithVeryVeryVeryLongName | MyClassWithVeryVeryVeryLongNameNumberTwo | int, short_param: str",
      new String[]{"short_param: str"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg2>").getTextOffset())).check(
      "p, u: Literal[\"A\", \"B\", \"C\", \"D\", \"E\", \"F\", \"G\", \"H\", \"I\", \"J\", \"K\", \"L\", \"M\", \"N\", \"O\", " +
      "\"P\", \"Q\", \"R\", \"S\", \"T\", \"U\", \"V\", \"W\", \"X\", \"Y\", \"Z\"], l: Lower"
      , new String[]{
        "u: Literal[\"A\", \"B\", \"C\", \"D\", \"E\", \"F\", \"G\", \"H\", \"I\", \"J\", \"K\", \"L\", \"M\", \"N\", \"O\", \"P\", " +
        "\"Q\", \"R\", \"S\", \"T\", \"U\", \"V\", \"W\", \"X\", \"Y\", \"Z\"], "});
  }

  @TestFor(issues = "PY-93911")
  @Test
  public void testLoneStarParameter() {
    final Map<String, PsiElement> test = paramInfo.get().loadTest(1);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg1>").getTextOffset())).check("*", new String[]{""});
  }

  // PY-46053
  @Test
  public void testLongStarSlashParameter() {
    final Map<String, PsiElement> test = paramInfo.get().loadTest(4);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg1>").getTextOffset())).check(
      "a, /, b: Upper, *, c: Upper",
      new String[]{""});

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg2>").getTextOffset())).check(
      "a, /, b: Literal[\"A\", \"B\", \"C\", \"D\", \"E\", \"F\", \"G\", \"H\", \"I\", \"J\", \"K\", \"L\", \"M\", \"N\", \"O\", " +
      "\"P\", \"Q\", \"R\", \"S\", \"T\", \"U\", \"V\", \"W\", \"X\", \"Y\", \"Z\"], *, c: Upper"
      , new String[]{
        "b: Literal[\"A\", \"B\", \"C\", \"D\", \"E\", \"F\", \"G\", \"H\", \"I\", \"J\", \"K\", \"L\", \"M\", \"N\", \"O\", \"P\", " +
        "\"Q\", \"R\", \"S\", \"T\", \"U\", \"V\", \"W\", \"X\", \"Y\", \"Z\"], "});

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg3>").getTextOffset())).check(
      "a, /, b: Upper, *, c: Upper"
      , new String[]{""});

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg4>").getTextOffset())).check(
      "a, /, b: Upper, *, c: Literal[\"A\", \"B\", \"C\", \"D\", \"E\", \"F\", \"G\", \"H\", \"I\", \"J\", \"K\", \"L\", \"M\", " +
      "\"N\", \"O\", \"P\", \"Q\", \"R\", \"S\", \"T\", \"U\", \"V\", \"W\", \"X\", \"Y\", \"Z\"]"
      , new String[]{
        "c: Literal[\"A\", \"B\", \"C\", \"D\", \"E\", \"F\", \"G\", \"H\", \"I\", \"J\", \"K\", \"L\", \"M\", \"N\", \"O\", \"P\", " +
        "\"Q\", \"R\", \"S\", \"T\", \"U\", \"V\", \"W\", \"X\", \"Y\", \"Z\"]"});
  }

  // PY-46053
  @Test
  public void testLongTypeHintMultiline() {
    final Map<String, PsiElement> test = paramInfo.get().loadTest(2);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg1>").getTextOffset())).check(
      "parameter: Literal[\"A\", \"B\", \"C\", \"D\", \"E\", \"F\", \"G\", \"H\", \"I\", \"J\", \"K\", \"L\", \"M\", \"N\", \"O\", " +
      "\"P\", \"Q\", \"R\", \"S\", \"T\", \"U\", \"V\", \"W\", \"X\", \"Y\", \"Z\"] | MyClassWithVeryVeryVeryLongName | int, " +
      "short_param: str"
      , new String[]{
        "parameter: Literal[\"A\", \"B\", \"C\", \"D\", \"E\", \"F\", \"G\", \"H\", \"I\", \"J\", \"K\", \"L\", \"M\", \"N\", \"O\", " +
        "\"P\", \"Q\", \"R\", \"S\", \"T\", \"U\", \"V\", \"W\", \"X\", \"Y\", \"Z\"] | MyClassWithVeryVeryVeryLongName | int, "});

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> test.get("<arg2>").getTextOffset())).check(
      "parameter: MyClassWithVeryVeryVeryLongName | Upper | int, short_param: str"
      , new String[]{"short_param: str"});
  }

  // PY-49946
  @Test
  public void testInitializingDataclassKwOnlyOnClass() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(4);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("b: int, *, a: int", new String[]{"b: int, "});
    // non-working case PY-39461
    //feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a: int, *, b: int", new String[]{"a: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("*, a: int, b: int", new String[]{"*, a: int"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("*, a: int", new String[]{"*, a: int"});
  }

  // PY-49946
  @Test
  public void testInitializingDataclassKwOnlyOnField() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(5);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("b: int, *, a: int", new String[]{"b: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a: int, *, b: int", new String[]{"a: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("*, a: int, b: int", new String[]{"*, a: int"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("*, a: int", new String[]{"*, a: int"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg5>").getTextOffset())).check("a: int, *, b: int", new String[]{"a: int, "});
  }

  // PY-53693
  @Test
  public void testInitializingDataclassKwOnlyAttribute() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(6);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a: int, *, b: int", new String[]{"a: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a: int, b: int", new String[]{"a: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("a: int, qq: int, *, b: int", new String[]{"a: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("a: int, c: int, *, b: int, d: int", new String[]{"a: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg5>").getTextOffset())).check("a: int, *, b: int, qq: int", new String[]{"a: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg6>").getTextOffset())).check("a: str", new String[]{"a: str"});
  }

  // PY-54560
  @Test
  public void testInitializingDataclassTransformFieldSpecifierKwOnlyArgumentDecoratorApiFunctionSpecifiers() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(5);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check(
      "not_kw_only_spec_default: int, not_kw_only_spec_arg: int, *, kw_only_inferred: int, kw_only_spec_default: int, kw_only_spec_arg: int",
      new String[]{"not_kw_only_spec_default: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check(
      "not_kw_only_spec_default: int, not_kw_only_spec_arg: int, *, kw_only_inferred: int, kw_only_spec_default: int, kw_only_spec_arg: int",
      new String[]{"not_kw_only_spec_default: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check(
      "not_kw_only_spec_default: int, not_kw_only_spec_arg: int, not_kw_only_inferred: int, *, kw_only_spec_default: int, kw_only_spec_arg: int",
      new String[]{"not_kw_only_spec_default: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check(
      "not_kw_only_spec_default: int, not_kw_only_spec_arg: int, not_kw_only_inferred: int, *, kw_only_spec_default: int, kw_only_spec_arg: int",
      new String[]{"not_kw_only_spec_default: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg5>").getTextOffset())).check(
      "not_kw_only_spec_default: int, not_kw_only_spec_arg: int, not_kw_only_inferred: int, *, kw_only_spec_default: int, kw_only_spec_arg: int",
      new String[]{"not_kw_only_spec_default: int, "});
  }

  // PY-54560
  @Test
  public void testInitializingDataclassTransformFieldSpecifierKwOnlyArgumentBaseClassApiClassSpecifiers() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(5);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check(
      "not_kw_only_spec_default: int, not_kw_only_spec_arg: int, *, kw_only_inferred: int, kw_only_spec_default: int, kw_only_spec_arg: int",
      new String[]{"not_kw_only_spec_default: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check(
      "not_kw_only_spec_default: int, not_kw_only_spec_arg: int, *, kw_only_inferred: int, kw_only_spec_default: int, kw_only_spec_arg: int",
      new String[]{"not_kw_only_spec_default: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check(
      "not_kw_only_spec_default: int, not_kw_only_spec_arg: int, not_kw_only_inferred: int, *, kw_only_spec_default: int, kw_only_spec_arg: int",
      new String[]{"not_kw_only_spec_default: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check(
      "not_kw_only_spec_default: int, not_kw_only_spec_arg: int, not_kw_only_inferred: int, *, kw_only_spec_default: int, kw_only_spec_arg: int",
      new String[]{"not_kw_only_spec_default: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg5>").getTextOffset())).check(
      "not_kw_only_spec_default: int, not_kw_only_spec_arg: int, not_kw_only_inferred: int, *, kw_only_spec_default: int, kw_only_spec_arg: int",
      new String[]{"not_kw_only_spec_default: int, "});
  }

  // PY-54560
  @Test
  public void testInitializingDataclassTransformFieldSpecifierInitArgument() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(1);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("init_spec_param: int, init_inferred: int",
                                                          new String[]{"init_spec_param: int, "});
  }

  // PY-54560
  @Test
  public void testInitializingDataclassTransformDistinguishingFieldSpecifierFromDefaults() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(1);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check(
      "field1: int, field2: int = ..., field3: int = not_field(), field4: int = not_field(default=42)", new String[]{"field1: int, "});
  }

  // PY-54560
  @Test
  public void testInitializingDataclassTransformOverridingAncestorFieldType() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(1);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("super_attr: str, sub_attr: int", new String[]{"super_attr: str, "});
  }

  // PY-54560
  @Test
  public void testInitializingDataclassTransformFieldAlias() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(1);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("foo: int, bar: int", new String[]{"foo: int, "});
  }

  // PY-49946
  @Test
  public void testInitializingDataclassKwOnlyOnClassOverridingHierarchy() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(3);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a: int", new String[]{"a: int"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("*, a: int", new String[]{"*, a: int"});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("*, a: int", new String[]{"*, a: int"});
  }

  // PY-61139
  @Test
  public void testDoNotInferLiteralStringForParametersWithStrLiteralDefaultValue() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(1);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("s: str = 'foo'", new String[]{"s: str = 'foo'"});
  }

  // PY-55044
  @Test
  public void testTypedDictKwdFunction() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(3);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a: int, *, name: str, year: int", new String[]{"a: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a: int, *, name: str, year: int", new String[]{"name: str, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("a: int, *, name: str, year: int", new String[]{"year: int"});
  }

  // PY-55044
  @Test
  public void testTypedDictWithRequiredKeyKwdFunction() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(3);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a: int, *, name: str = ..., year: int", new String[]{"a: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a: int, *, name: str = ..., year: int", new String[]{"name: str = ..., "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("a: int, *, name: str = ..., year: int", new String[]{"year: int"});
  }

  // PY-55044
  @Test
  public void testTypedDictWithNotRequiredKeyKwdFunction() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(3);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a: int, *, name: str = ..., year: int", new String[]{"a: int, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a: int, *, name: str = ..., year: int", new String[]{"name: str = ..., "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("a: int, *, name: str = ..., year: int", new String[]{"year: int"});
  }

  // PY-23067
  @Test
  public void testFunctoolsWraps() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(2);

    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("s: str, b: bool", new String[]{"s: str, "});
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("s: str, b: bool", new String[]{"b: bool"});
  }

  // PY-58497
  @Test
  public void testSimplePopupWithHintsOff() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(5);
    paramInfo.get().feignCtrlPWithHintsForHighlightedOnly(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a: int, b, c, d, e", new String[]{"a: int, "});
    paramInfo.get().feignCtrlPWithHintsForHighlightedOnly(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("a, b: str, c, d, e", new String[]{"b: str, "});
    paramInfo.get().feignCtrlPWithHintsForHighlightedOnly(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("a, b, c: bool, d, e", new String[]{"c: bool, "});
    paramInfo.get().feignCtrlPWithHintsForHighlightedOnly(ReadAction.computeBlocking(() -> marks.get("<arg4>").getTextOffset())).check("a, b, c, d: list[Unknown], e", new String[]{"d: list[Unknown], "});
    paramInfo.get().feignCtrlPWithHintsForHighlightedOnly(ReadAction.computeBlocking(() -> marks.get("<arg5>").getTextOffset())).check("a, b, c, d, e: set[Unknown]", new String[]{"e: set[Unknown]"});
  }

  // PY-58497
  @Test
  public void testSimplePopupWithHintsOffAndDefaultArgument() {
    Map<String, PsiElement> marks = paramInfo.get().loadTest(1);
    paramInfo.get().feignCtrlPWithHintsForHighlightedOnly(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("a, b, c: str = \"default\"",
                                                                                     new String[]{"c: str = \"default\""});
  }

  // PY-76149
  @Test
  public void testDataclassTransformConstructorSignatureWithFieldsAnnotatedWithGenericDescriptor() {
    final Map<String, PsiElement> marks = paramInfo.get().loadTest(1);
    paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("id: int, name: str, year: int, new: bool", new String[]{"id: int, "});
  }

  // PY-78250
  @Test
  public void testInitializingGenericDataclassWithDefaultType() {
    paramInfo.get().runWithLanguageLevel(LanguageLevel.PYTHON313, () -> {
      final Map<String, PsiElement> marks = paramInfo.get().loadTest(1);
      paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("x: T", new String[]{"x: T"});
    });
  }

  // PY-78250
  @Test
  public void testInitializingGenericDataclass() {
    paramInfo.get().runWithLanguageLevel(LanguageLevel.PYTHON313, () -> {
      final Map<String, PsiElement> marks = paramInfo.get().loadTest(2);
      paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("x: T", new String[]{"x: T"});
      paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("x: T", new String[]{"x: T"});
    });
  }

  @TestFor(issues = "PY-89069")
  @Test
  public void testTypeParameterBound() {
    paramInfo.get().runWithLanguageLevel(LanguageLevel.PYTHON313, () -> {
      final Map<String, PsiElement> marks = paramInfo.get().loadTest(3);
      paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg1>").getTextOffset())).check("bar: T ≤: str", new String[]{"bar: T ≤: str"});
      paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg2>").getTextOffset())).check("bar: T ≤: int | str", new String[]{"bar: T ≤: int | str"});
      paramInfo.get().feignCtrlP(ReadAction.computeBlocking(() -> marks.get("<arg3>").getTextOffset())).check("bar: T", new String[]{"bar: T"});
    });
  }
}
