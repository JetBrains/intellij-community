// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.refactoring.changeSignature;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.refactoring.BaseRefactoringProcessor;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PySyntaxCoreBundle;
import com.jetbrains.python.PythonFileType;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.documentation.docstrings.DocStringFormat;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PySingleStarParameter;
import com.jetbrains.python.psi.PySlashParameter;
import com.jetbrains.python.refactoring.PyRefactoringBundle;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static com.intellij.refactoring.changeSignature.ParameterInfo.NEW_PARAMETER;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * User : ktisha
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@SuppressWarnings("ArraysAsListWithZeroOrOneArgument")
@Subsystems.Refactoring
@Layers.Functional
public class PyChangeSignatureTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testChooseSuperMethod() {
    doChangeSignatureTest("baz", null);
  }

  @Test
  public void testChangeFunctionName() {
    doChangeSignatureTest("bar", null);
  }

  @Test
  public void testRemovePositionalParam() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "a", null, false)));
  }

  @Test
  public void testRemoveFirstPositionalParam() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(1, "b", null, false)));
  }

  @Test
  public void testRemoveKeyedParam() { //PY-9753
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "tries", null, false),
                                              new PyParameterInfo(2, "delay", "3", true),
                                              new PyParameterInfo(3, "backoff", "1", true),
                                              new PyParameterInfo(4, "exceptions_to_check", "Exception", true),
                                              new PyParameterInfo(5, "retry_for_lambda", "None", true)));
  }

  @Test
  public void testSwitchPositionalParam() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(1, "b", null, false), new PyParameterInfo(0, "a", null, false)));
  }

  @Test
  public void testAddPositionalParam() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "a", null, false), new PyParameterInfo(1, "b", null, false),
                                              new PyParameterInfo(NEW_PARAMETER, "c", "3", false)));
  }

  @Test
  public void testAddDefaultParamAtEnd() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "a", null, false), new PyParameterInfo(1, "b", null, false),
                                              new PyParameterInfo(NEW_PARAMETER, "c", "3", true)));
  }

  // PY-24607
  @Test
  public void testNewParameterWithSignatureDefaultMakesSubsequentExistingParametersUseKeywordArguments() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "a", null, false),
                                              new PyParameterInfo(NEW_PARAMETER, "d", "1", true),
                                              new PyParameterInfo(1, "b", "None", true)));
  }

  // PY-26715
  @Test
  public void testMovedExistingParameterUsingSignatureDefaultMakesSubsequentExistingParametersUseKeywordArguments() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(1, "b", "None", true),
                                              new PyParameterInfo(0, "a", "None", true)));
  }

  @Test
  public void testRemoveDefaultFromParam() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "a", null, false), new PyParameterInfo(1, "b", "2", false)));
  }

  // PY-15143
  @Test
  public void testRemoveDefaultFromParamWithoutReplacement() {
    final PyParameterInfo first = new PyParameterInfo(0, "arg", null, false);
    final PyParameterInfo second = new PyParameterInfo(NEW_PARAMETER, "vvv", "xxx", false);
    doValidationTest(null, Arrays.asList(first, second), PyRefactoringBundle.message("refactoring.change.signature.dialog.validation.default.missing"));
  }

  @Test
  public void testUpdateDocstring() {
    py.get().getIndentOptions().INDENT_SIZE = 2;
    final PyParameterInfo a = new PyParameterInfo(0, "a", null, false);
    final PyParameterInfo d1 = new PyParameterInfo(1, "d", "1", true);
    d1.setName("d1");
    doChangeSignatureTest(null, Arrays.asList(a, d1));
  }

  @Test
  public void testFixDocstringRemove() {
    py.get().getIndentOptions().INDENT_SIZE = 2;
    py.get().runWithDocStringFormat(DocStringFormat.REST,
                           () -> doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "a", null, false))));
  }

  // PY-9795
  @Test
  public void testFixGoogleDocStringRemoveMultiple() {
    py.get().runWithDocStringFormat(DocStringFormat.GOOGLE, () -> doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "a", null, false),
                                                                                               new PyParameterInfo(3, "d", null, false))));
  }

  // PY-16761
  @Test
  public void testGoogleDocStringRemoveVarargs() {
    py.get().runWithDocStringFormat(DocStringFormat.GOOGLE,
                           () -> doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "x", null, false))));
  }

  @Test
  public void testFixSphinxDocStringRemoveMultiple() {
    py.get().runWithDocStringFormat(DocStringFormat.REST, () -> doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "a", null, false),
                                                                                             new PyParameterInfo(3, "d", null, false))));
  }

  @Test
  public void testOrdinaryMethod() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "self", null, false), new PyParameterInfo(1, "a", null, true),
                                              new PyParameterInfo(NEW_PARAMETER, "b", "2", false)));
  }

  // PY-33487
  @Test
  public void testClassMethod() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "cls", null, false),
                                               new PyParameterInfo(2, "arg2", null, false),
                                               new PyParameterInfo(1, "arg1", null, false)));
  }

  // PY-30874
  @Test
  public void testNonStandardSelfParameterName() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "s", null, false),
                                              new PyParameterInfo(2, "y", null, false),
                                              new PyParameterInfo(1, "x", null, false)));
  }

  @Test
  public void testKeywordParam() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "a", null, false),
                                              new PyParameterInfo(NEW_PARAMETER, "b", "2", false)));
  }

  @Test
  public void testParamAnnotation() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "b", null, false)));
  }

  @Test
  public void testKwArgs() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "param", null, false),
                                              new PyParameterInfo(1, "**kwargs", null, false)));
  }

  @Test
  public void testKeywordOnlyParams() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "param", null, false),
                                              new PyParameterInfo(NEW_PARAMETER, PySingleStarParameter.TEXT, null, false),
                                              new PyParameterInfo(NEW_PARAMETER, "a", "2", false)));
  }

  @Test
  public void testKeywordOnlyParamRemoveDefaultValue() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "my", "None", false),
                                              new PyParameterInfo(1, PySingleStarParameter.TEXT, null, false),
                                              new PyParameterInfo(2, "param", null, false)));
  }

  @Test
  public void testKeywordOnlyParamRemoveDefaultValue1() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "my", "None", false),
                                              new PyParameterInfo(1, PySingleStarParameter.TEXT, null, false),
                                              new PyParameterInfo(2, "param", "1", true)));
  }

  @Test
  public void testKeywordOnlyParamRemoveDefaultValue2() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "my", "None", true),
                                              new PyParameterInfo(1, PySingleStarParameter.TEXT, null, false),
                                              new PyParameterInfo(2, "param", "1", false)));
  }

  @Test
  public void testRenameOverriding() {
    doChangeSignatureTest("m1", Arrays.asList(new PyParameterInfo(0, "self", null, false)));
  }

  @Test
  public void testDuplicateParam() {
    doChangeSignatureTest("some_function_name", Arrays.asList(new PyParameterInfo(0, "argument_1", null, false),
                                                              new PyParameterInfo(2, "opt2", "None", true),
                                                              new PyParameterInfo(3, "**extra_info", null, false)));
  }
  @Test
  public void testMoveParam() {
    doChangeSignatureTest("f1", Arrays.asList(new PyParameterInfo(1, "b", "2", true),
                                                new PyParameterInfo(0, "a", "1", true)));
  }

  @Test
  public void testMoveRenameParam() {
    final PyParameterInfo b = new PyParameterInfo(NEW_PARAMETER, "b", "1", false);
    final PyParameterInfo a = new PyParameterInfo(0, "a", "2", true);
    a.setName("a2");
    doChangeSignatureTest("foo", Arrays.asList(b,
                                               a));
  }

  @Test
  public void testKeywordOnlyMove() {
    doChangeSignatureTest("f", Arrays.asList(new PyParameterInfo(2, "param2", null, false),
                                             new PyParameterInfo(0, PySingleStarParameter.TEXT, null, false),
                                             new PyParameterInfo(1, "param1", null, false)));
  }

  // PY-8599
  @Test
  public void testRenameStarredParameters() {
    final PyParameterInfo argsParam = new PyParameterInfo(1, "*args", null, false);
    argsParam.setName("*foo");
    final PyParameterInfo kwargsParam = new PyParameterInfo(2, "**kwargs", null, false);
    kwargsParam.setName("**bar");
    doChangeSignatureTest("func", Arrays.asList(new PyParameterInfo(0, "arg1", null, false), argsParam, kwargsParam));
  }

  @Test
  public void testRenameAndMoveParam() {
    final PyParameterInfo p2 = new PyParameterInfo(1, "p2", null, false);
    final PyParameterInfo p1 = new PyParameterInfo(0, "p1", null, false);
    p1.setName("p");
    doChangeSignatureTest("f", Arrays.asList(p2,
                                             p1));
  }

  @Test
  public void testEmptyParameterName() {
    doValidationTest(null, Arrays.asList(new PyParameterInfo(NEW_PARAMETER, "", "2", true)),
                     PyRefactoringBundle.message("refactoring.change.signature.dialog.validation.parameter.name"));
  }

  @Test
  public void testDecorator() {
    doChangeSignatureTest("decorator", Arrays.asList(new PyParameterInfo(0, "arg1", null, false)));
  }

  // PY-8098
  @Test
  public void testNewParameterWithCallDefaultBeforeExistingWithoutDefault() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(NEW_PARAMETER, "a", "2", false),
                                              new PyParameterInfo(0, "b", null, false)));
  }

  // PY-8096
  @Test
  public void testNewParameterWithoutSignatureDefaultAfterExistingWithSignatureDefault() {
    doValidationTest(null, Arrays.asList(new PyParameterInfo(0, "b", "1", true),
                                         new PyParameterInfo(NEW_PARAMETER, "a", "2", false)),
                     PySyntaxCoreBundle.message("ANN.non.default.param.after.default"));
  }

  @Test
  public void testNewParameterWithSignatureDefaultBeforeExistingWithoutSignatureDefault() {
    doValidationTest(null, Arrays.asList(new PyParameterInfo(NEW_PARAMETER, "a", "2", true),
                                         new PyParameterInfo(0, "b", null, false)),
                     PySyntaxCoreBundle.message("ANN.non.default.param.after.default"));
  }

  @Test
  public void testNewParameterWithSignatureDefaultBeforeNewWithoutSignatureDefault() {
    doValidationTest(null, Arrays.asList(new PyParameterInfo(NEW_PARAMETER, "a", "2", true),
                                         new PyParameterInfo(NEW_PARAMETER, "b", null, false)),
                     PySyntaxCoreBundle.message("ANN.non.default.param.after.default"));
  }

  @Test
  public void testMovingExistingParameterWithSignatureDefaultBeforeExistingWithoutSignatureDefault() {
    doValidationTest(null, Arrays.asList(new PyParameterInfo(1, "b", "1", true),
                                         new PyParameterInfo(0, "a", null, false)),
                     PySyntaxCoreBundle.message("ANN.non.default.param.after.default"));
  }

  // PY-14774
  @Test
  public void testAnnotationsForStarredParametersAreNotShownInDialog() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON34, () -> {
      myFixture.configureByText(PythonFileType.INSTANCE, "def func(a, b:int, *args: tuple, c:list, d:str='foo', ** kwargs:dict):\n" +
                                                         "    pass");
      final PyFunction function = ReadAction.computeBlocking(() -> (PyFunction)new PyChangeSignatureHandler().findTargetMember(myFixture.getFile(), myFixture.getEditor()));
      assertNotNull(function);
      final List<String> expected = Arrays.asList("a", "b", "*args", "c", "d", "**kwargs");
      final List<PyParameterInfo> parameters = ReadAction.computeBlocking(() -> new PyMethodDescriptor(function).getParameters());
      assertEquals(expected, ContainerUtil.map(parameters, info -> info.getOldName()));
    });
  }

  @Test
  public void testDuplicateNamesOfStarredParameters() {
    final PyParameterInfo firstParam = new PyParameterInfo(0, "*foo", null, false);
    firstParam.setName("*bar");
    doValidationTest(null, Arrays.asList(firstParam, new PyParameterInfo(1, "**bar", null, false)),
                     PySyntaxCoreBundle.message("ANN.duplicate.param.name"));
  }

  @Test
  public void testMultipleSingleStarredParameters() {
    final PyParameterInfo firstParam = new PyParameterInfo(0, "foo", null, false);
    firstParam.setName("*foo");
    doValidationTest(null, Arrays.asList(firstParam, new PyParameterInfo(1, "*bar", null, false)),
                     PyRefactoringBundle.message("refactoring.change.signature.dialog.validation.multiple.star"));
  }

  @Test
  public void testMultipleDoubleStarredParameters() {
    final PyParameterInfo firstParam = new PyParameterInfo(0, "foo", null, false);
    firstParam.setName("**foo");
    doValidationTest(null, Arrays.asList(firstParam, new PyParameterInfo(1, "**bar", null, false)),
                     PyRefactoringBundle.message("refactoring.change.signature.dialog.validation.multiple.double.star"));
  }

  @Test
  public void testParameterNameWithMoreThanTwoStars() {
    final PyParameterInfo firstParam = new PyParameterInfo(0, "**kwargs", null, false);
    firstParam.setName("***kwargs");
    doValidationTest(null, Arrays.asList(firstParam), PyRefactoringBundle.message("refactoring.change.signature.dialog.validation.parameter.name"));
  }

  // PY-22971
  @Test
  public void testTopLevelOverloadsAndImplementationChangeOverload() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON35, this::doUnchangedSignatureTest);
  }

  // PY-22971
  @Test
  public void testTopLevelOverloadsAndImplementationChangeImplementation() {
    doChangeSignatureTest(null, Collections.emptyList());
  }

  // PY-22971
  @Test
  public void testTopLevelOverloadsAndImplementationChangeCall() {
    doChangeSignatureTest(null, Collections.emptyList());
  }

  // PY-22971
  @Test
  public void testOverloadsAndImplementationInClassChangeOverload() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON35, this::doUnchangedSignatureTest);
  }

  // PY-22971
  @Test
  public void testOverloadsAndImplementationInClassChangeImplementation() {
    doChangeSignatureTest(null, Collections.singletonList(new PyParameterInfo(0, "self", null, false)));
  }

  // PY-22971
  @Test
  public void testOverloadsAndImplementationInClassChangeCall() {
    doChangeSignatureTest(null, Collections.singletonList(new PyParameterInfo(0, "self", null, false)));
  }

  // PY-24288
  @Test
  public void testKeywordParameterAlreadyExists() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "x", null, false),
                                              new PyParameterInfo(NEW_PARAMETER, "foo", "None", true),
                                              new PyParameterInfo(1, "**kwargs", null, false)));
  }

  // PY-24480
  @Test
  public void testAddParameterBeforeVararg() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(NEW_PARAMETER, "x", "42", false),
                                              new PyParameterInfo(0, "*args", null, false)));
  }

  // PY-24479
  @Test
  public void testRemoveParameterBeforeVararg() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "x", null, false),
                                              new PyParameterInfo(2, "*args", null, false)));
  }

  // PY-16683
  @Test
  public void testKeywordOnlyParameter() {
    py.get().runWithLanguageLevel(
      LanguageLevel.PYTHON34,
      () ->
        doChangeSignatureTest(null,
                              Arrays.asList(
                                new PyParameterInfo(0, "x", null, false),
                                new PyParameterInfo(1, "*args", null, false),
                                new PyParameterInfo(NEW_PARAMETER, "foo", "None", false)
                              )
        )
    );
  }

  // PY-24602
  @Test
  public void testScatteredKwargsArgsRemoveParam() {
    doChangeSignatureTest("f", Arrays.asList(new PyParameterInfo(0, "x", null, false),
                                             new PyParameterInfo(2, "**kwargs", null, false)));
  }

  // PY-24602
  @Test
  public void testScatteredKwargsArgsRenameParam() {
    doChangeSignatureTest("f", Arrays.asList(new PyParameterInfo(0, "x", null, false),
                                             new PyParameterInfo(1, "bar", null, false),
                                             new PyParameterInfo(2, "**kwargs", null, false)));
  }

  // PY-24602
  @Test
  public void testScatteredKwargsArgsRemoveParamBefore() {
    doChangeSignatureTest("f", Arrays.asList(new PyParameterInfo(1, "foo", null, false),
                                             new PyParameterInfo(2, "**kwargs", null, false)));
  }

  // PY-24602
  @Test
  public void testScatteredKwargsArgsAddParamAfter() {
    doChangeSignatureTest("f", Arrays.asList(new PyParameterInfo(0, "x", null, false),
                                             new PyParameterInfo(1, "foo", null, false),
                                             new PyParameterInfo(NEW_PARAMETER, "y", "None", false),
                                             new PyParameterInfo(2, "**kwargs", null, false)));
  }

  // PY-24602
  @Test
  public void testScatteredKwargsArgsAddParamAfterWithDefault() {
    doChangeSignatureTest("f", Arrays.asList(new PyParameterInfo(0, "x", null, false),
                                             new PyParameterInfo(1, "foo", null, false),
                                             new PyParameterInfo(NEW_PARAMETER, "y", "None", true),
                                             new PyParameterInfo(2, "**kwargs", null, false)));
  }

  // PY-24602
  @Test
  public void testScatteredKwargsArgsSwapParams() {
    doChangeSignatureTest("f", Arrays.asList(new PyParameterInfo(0, "foo", null, false),
                                             new PyParameterInfo(1, "x", null, false),
                                             new PyParameterInfo(2, "**kwargs", null, false)));
  }

  // PY-24609
  @Test
  public void testRemoveKeywordFromArgumentBeforeVararg() {
    doChangeSignatureTest("f", Arrays.asList(new PyParameterInfo(0, "y", null, false),
                                             new PyParameterInfo(2, "x", null, false),
                                             new PyParameterInfo(1, "*args", null, false)));
  }

  // PY-24609
  @Test
  public void testKeepKeywordOfArgumentBeforeEmptyVararg() {
    doChangeSignatureTest("f", Arrays.asList(new PyParameterInfo(0, "y", null, false),
                                             new PyParameterInfo(2, "x", null, false),
                                             new PyParameterInfo(1, "*args", null, false)));
  }

  // PY-38076
  @Test
  public void testUsedDictionaryUnpackingPreserved() {
    doChangeSignatureTest("func", Arrays.asList(new PyParameterInfo(0, "foo", null, false),
                                                new PyParameterInfo(1, "bar", null, false),
                                                new PyParameterInfo(NEW_PARAMETER, "baz", "42", true),
                                                new PyParameterInfo(2, "**kwargs", null, false)));
  }

  // PY-38076
  @Test
  public void testUnusedDictionaryUnpackingRemoved() {
    doChangeSignatureTest("func", Arrays.asList(new PyParameterInfo(0, "foo", null, false),
                                                new PyParameterInfo(1, "bar", null, false)));
  }

  // PY-22023
  @Test
  public void testOtherDunderInitInHierarchyNotModified() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "self", null, false),
                                              new PyParameterInfo(1, "foo", null, false),
                                              new PyParameterInfo(NEW_PARAMETER, "bar", "42", false)));
  }

  // PY-22023
  @Test
  public void testOtherDunderNewInHierarchyNotModified() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "cls", null, false),
                                              new PyParameterInfo(1, "foo", null, false),
                                              new PyParameterInfo(NEW_PARAMETER, "bar", "42", false)));
  }

  // PY-41230
  @Test
  public void testPositionalOnlyMarkerTurnsKeywordArgumentIntoPositional() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "a", null, false),
                                              new PyParameterInfo(NEW_PARAMETER, PySlashParameter.TEXT, null, false),
                                              new PyParameterInfo(1, "b", null, false)));
  }

  // PY-41230
  @Test
  public void testPositionalOnlyMarkerPropagatesExistingParameterSignatureDefaultToCall() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "a", "None", true),
                                              new PyParameterInfo(1, "b", "None", true),
                                              new PyParameterInfo(NEW_PARAMETER, PySlashParameter.TEXT, null, false)));
  }

  // PY-41230
  @Test
  public void testPositionalOnlyMarkerPropagatesNewParameterSignatureDefaultToCall() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(NEW_PARAMETER, "a", "None", true),
                                              new PyParameterInfo(0, "b", "None", true),
                                              new PyParameterInfo(1, PySlashParameter.TEXT, null, false)));
  }

  // PY-42682
  @Test
  public void testAddPositionalVarargToKeywordVararg() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(NEW_PARAMETER, "*args", null, false),
                                              new PyParameterInfo(0, "**kwargs", null, false)));
  }

  // PY-42682
  @Test
  public void testAddKeywordVarargAsLastParameter() {
    doChangeSignatureTest(null, Arrays.asList(new PyParameterInfo(0, "a", "1", true),
                                              new PyParameterInfo(NEW_PARAMETER, "**kwargs", null, false)));
  }

  @Test
  public void testPositionalOnlyMarkerAsFirstParameter() {
    doValidationTest(null, Arrays.asList(new PyParameterInfo(NEW_PARAMETER, PySlashParameter.TEXT, null, false),
                                         new PyParameterInfo(0, "a", null, false)),
                     PySyntaxCoreBundle.message("ANN.named.parameters.before.slash"));
  }

  @Test
  public void testDuplicatedPositionalOnlyMarker() {
    doValidationTest(null, Arrays.asList(new PyParameterInfo(0, "a", null, false),
                                         new PyParameterInfo(1, PySlashParameter.TEXT, null, false),
                                         new PyParameterInfo(2, "b", null, false),
                                         new PyParameterInfo(NEW_PARAMETER, PySlashParameter.TEXT, null, false)),
                     PySyntaxCoreBundle.message("ANN.multiple.slash"));
  }

  @Test
  public void testPositionalOnlyMarkerAfterPositionalVararg() {
    doValidationTest(null, Arrays.asList(new PyParameterInfo(0, "*args", null, false),
                                         new PyParameterInfo(NEW_PARAMETER, PySlashParameter.TEXT, null, false)),
                     PySyntaxCoreBundle.message("ANN.slash.param.after.vararg"));
  }

  @Test
  public void testPositionalOnlyMarkerAfterKeywordOnlyMarker() {
    doValidationTest(null, Arrays.asList(new PyParameterInfo(0, "a", null, false),
                                         new PyParameterInfo(1, PySingleStarParameter.TEXT, null, false),
                                         new PyParameterInfo(2, "b", null, false),
                                         new PyParameterInfo(NEW_PARAMETER, PySlashParameter.TEXT, null, false)),
                     PySyntaxCoreBundle.message("ANN.slash.param.after.vararg"));
  }

  @Test
  public void testPositionalOnlyMarkerAfterKeywordVararg() {
    doValidationTest(null, Arrays.asList(new PyParameterInfo(0, "**kwargs", null, false),
                                         new PyParameterInfo(NEW_PARAMETER, PySlashParameter.TEXT, null, false)),
                     PySyntaxCoreBundle.message("ANN.slash.param.after.keyword"));
  }

  @Test
  public void testDuplicatedKeywordOnlyMarker() {
    doValidationTest(null, Arrays.asList(new PyParameterInfo(0, "a", null, false),
                                         new PyParameterInfo(1, PySingleStarParameter.TEXT, null, false),
                                         new PyParameterInfo(2, "b", null, false),
                                         new PyParameterInfo(NEW_PARAMETER, PySingleStarParameter.TEXT, null, false)),
                     PyRefactoringBundle.message("refactoring.change.signature.dialog.validation.multiple.star"));
  }

  public void doChangeSignatureTest(@Nullable String newName, @Nullable List<PyParameterInfo> parameters) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("refactoring/changeSignature/" + py.get().getTestName(true) + ".before.py");
    changeSignature(newName, parameters);
    myFixture.checkResultByFile("refactoring/changeSignature/" + py.get().getTestName(true) + ".after.py");
  }

  private void doUnchangedSignatureTest() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("refactoring/changeSignature/" + py.get().getTestName(true) + ".before.py");
    ReadAction.runBlocking(() -> assertNull(new PyChangeSignatureHandler().findTargetMember(myFixture.getFile(), myFixture.getEditor())));
  }

  public void doValidationTest(@Nullable String newName, @Nullable List<PyParameterInfo> parameters, @Nullable String expected) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("refactoring/changeSignature/" + py.get().getTestName(true) + ".py");
    EdtTestUtil.runInEdtAndWait(() -> {
      final PyChangeSignatureHandler changeSignatureHandler = new PyChangeSignatureHandler();
      final PyFunction function = (PyFunction)changeSignatureHandler.findTargetMember(myFixture.getFile(), myFixture.getEditor());
      assertNotNull(function);

      final PyMethodDescriptor method = new PyMethodDescriptor(function);
      final TestPyChangeSignatureDialog dialog = new TestPyChangeSignatureDialog(function.getProject(), method);
      try {
        if (newName != null) {
          dialog.setNewName(newName);
        }
        if (parameters != null) {
          dialog.setParameterInfos(parameters);
        }

        final String validationError = dialog.validateAndCommitData();
        assertEquals(expected, validationError);
      }
      finally {
        Disposer.dispose(dialog.getDisposable());
      }
    });
  }

  private void changeSignature(@Nullable String newName, @Nullable List<PyParameterInfo> parameters) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    EdtTestUtil.runInEdtAndWait(() -> {
      final PyChangeSignatureHandler changeSignatureHandler = new PyChangeSignatureHandler();
      final PyFunction function = (PyFunction)changeSignatureHandler.findTargetMember(myFixture.getFile(), myFixture.getEditor());
      assertNotNull(function);
      final PyFunction newFunction;
      // Accept modifying the base method
      final TestDialog oldTestDialog = TestDialogManager.setTestDialog(TestDialog.OK);
      try {
        newFunction = PyChangeSignatureHandler.getSuperMethod(function);
      }
      finally {
        TestDialogManager.setTestDialog(oldTestDialog);
      }
      assertNotNull(newFunction);
      final PyMethodDescriptor method = new PyMethodDescriptor(newFunction);
      final TestPyChangeSignatureDialog dialog = new TestPyChangeSignatureDialog(newFunction.getProject(), method);
      try {
        if (newName != null) {
          dialog.setNewName(newName);
        }
        if (parameters != null) {
          dialog.setParameterInfos(parameters);
        }

        final String validationError = dialog.validateAndCommitData();
        assertNull(validationError);

        final BaseRefactoringProcessor baseRefactoringProcessor = dialog.createRefactoringProcessor();
        assert baseRefactoringProcessor instanceof PyChangeSignatureProcessor;

        final PyChangeSignatureProcessor processor = (PyChangeSignatureProcessor)baseRefactoringProcessor;
        processor.run();
      }
      finally {
        Disposer.dispose(dialog.getDisposable());
      }
    });
  }

  public static class TestPyChangeSignatureDialog extends PyChangeSignatureDialog {

    public TestPyChangeSignatureDialog(Project project, PyMethodDescriptor method) {
      super(project, method);
    }

    public void setNewName(String newName) {
      myNameField.setText(newName);
    }
  }
}
