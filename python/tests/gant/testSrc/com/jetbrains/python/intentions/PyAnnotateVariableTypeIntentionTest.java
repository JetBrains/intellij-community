// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.intentions;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.idea.TestFor;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.TestLoggerFactory;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PyPsiBundle;
import com.jetbrains.python.allure.Components;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyIntentionTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyIntentionTestFixtures.pyIntentionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * @author Mikhail Golubev
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/intentions/PyAnnotateVariableTypeIntentionTest")
@Subsystems.CodeInsight
@Components.Intentions
@Layers.Functional
public class PyAnnotateVariableTypeIntentionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyIntentionTestFixture> intention = pyIntentionFixture(moduleFixture);

  @Test
  public void testNotSuggestedForLocalAssignmentTargetWithAnnotation() {
    doNegativeTest();
  }

  @Test
  public void testNotSuggestedForLocalAssignmentTargetWithAheadOfTimeAnnotation() {
    doNegativeTest();
  }

  @Test
  public void testNotSuggestedForLocalAssignmentTargetWithTypeComment() {
    doNegativeTest();
  }

  @Test
  public void testNotSuggestedForComprehensionTarget() {
    doNegativeTest();
  }

  @Test
  public void testNotSuggestedForImportTarget() {
    doNegativeTest();
  }

  @Test
  public void testNotSuggestedForGlobalTarget() {
    doNegativeTest();
  }

  @Test
  public void testNotSuggestedForNonlocalTarget() {
    doNegativeTest();
  }

  @TestFor(issues = "PY-89517")
  @Test
  public void testNotSuggestedForEnumMember() {
    doNegativeTest();
  }

  @TestFor(issues = "PY-89517")
  @Test
  public void testNotSuggestedForEnumMemberDefinition() {
    doNegativeTest();
  }

  @Test
  public void testNotSuggestedForLocalAssignmentTargetWithUnresolvedAnnotation() {
    doNegativeTest();
  }

  @Test
  public void testNotSuggestedForLocalAssignmentTargetWithUnresolvedTypeComment() {
    doNegativeTest();
  }

  @Test
  public void testNotSuggestedForLocalAssignmentTargetWithUnresolvedAheadOfTimeAnnotation() {
    doNegativeTest();
  }

  @Test
  public void testNotSuggestedInstanceAttributeWithAnnotation() {
    doNegativeTest();
  }

  @Test
  public void testNotSuggestedInstanceAttributeWithTypeComment() {
    doNegativeTest();
  }

  @Test
  public void testAnnotationLocalSimpleAssignmentTarget() {
    doAnnotationTest();
  }

  @Test
  public void testAnnotationLocalSimpleAssignmentTargetInParentheses() {
    doAnnotationTest();
  }

  @Test
  public void testAnnotationLocalUnpackedAssignmentTarget() {
    doAnnotationTest();
  }

  @Test
  public void testAnnotationLocalChainedAssignmentTarget() {
    doAnnotationTest();
  }

  @Test
  public void testAnnotationLocalForTarget() {
    doAnnotationTest();
  }

  @Test
  public void testAnnotationLocalWithTarget() {
    doAnnotationTest();
  }

  @Test
  public void testAnnotationInstanceAttribute() {
    doAnnotationTest();
  }

  @Test
  public void testAnnotationInstanceAttributeDocstring() {
    doAnnotationTest();
  }

  @Test
  public void testAnnotationInstanceAttributeClassLevelAssignment() {
    doAnnotationTest();
  }

  @Test
  public void testAnnotationInstanceAttributeClassLevelAssignmentInAncestor() {
    doAnnotationTest();
  }

  @Test
  public void testTypeCommentInstanceAttribute() {
    doTypeCommentTest();
  }

  @Test
  public void testTypeCommentInstanceAttributePy3() {
    doTest(LanguageLevel.PYTHON30);
  }

  @Test
  public void testTypeCommentInstanceAttributeDocstring() {
    doTypeCommentTest();
  }

  @Test
  public void testTypeCommentInstanceAttributeClassLevelAssignment() {
    doTypeCommentTest();
  }

  @Test
  public void testTypeCommentInstanceAttributeClassLevelAssignmentInAncestor() {
    doTypeCommentTest();
  }

  @Test
  public void testTypeCommentLocalSimpleAssignmentTarget() {
    doTypeCommentTest();
  }

  @Test
  public void testTypeCommentLocalSimpleAssignmentTargetInParentheses() {
    doTypeCommentTest();
  }

  @Test
  public void testTypeCommentLocalUnpackedAssignmentTarget() {
    doTypeCommentTest();
  }

  @Test
  public void testTypeCommentComplexUnpackedAssignmentTarget() {
    doTypeCommentTest();
  }

  @Test
  public void testTypeCommentLocalChainedAssignmentTarget() {
    doTypeCommentTest();
  }

  @Test
  public void testTypeCommentLocalForTarget() {
    doTypeCommentTest();
  }

  @Test
  public void testTypeCommentLocalWithTarget() {
    doTypeCommentTest();
  }

  @Test
  public void testTypeCommentLocalSimpleAssignmentTargetWithExistingComment() {
    doTypeCommentTest();
  }

  @Test
  public void testTypeCommentLocalForTargetWithExistingComment() {
    doTypeCommentTest();
  }

  @Test
  public void testTypeCommentLocalWithTargetWithExistingComment() {
    doTypeCommentTest();
  }

  @Test
  public void testAnnotationImportTypingAny() {
    doMultiFileAnnotationTest();
  }

  @Test
  public void testAnnotationImportTypingUnion() {
    doMultiFileAnnotationTest(LanguageLevel.PYTHON36);
  }

  @Test
  public void testAnnotationImportTypingOptional() {
    doMultiFileAnnotationTest(LanguageLevel.PYTHON36);
  }

  @Test
  public void testAnnotationImportClassName() {
    doMultiFileAnnotationTest();
  }

  @Test
  public void testAnnotationAugmentedAssignment() {
    doAnnotationTest();
  }

  @Test
  public void testAnnotationMultiPathAugmentedAssignment() {
    doAnnotationTest();
  }

  @Test
  public void testNotSuggestedForAugmentedAssignmentWithAmbiguousTarget() {
    doNegativeTest();
  }

  @Test
  public void testNotSuggestedForUnresolvedAugmentedAssignmentTarget() {
    doNegativeTest();
  }

  // EA-240096
  @Test
  public void testNotSuggestedForCyclicAugmentedAssignmentNotHavingPrecedingTarget() {
    doNegativeTest();
  }

  @Test
  public void testAnnotationCaretAtReferenceEnd() {
    doAnnotationTest();
  }

  @Test
  public void testAnnotationCaretAtDefinitionNameEnd() {
    doAnnotationTest();
  }

  @Test
  public void testAnnotationClassObjectType() {
    doAnnotationTest();
  }

  @Test
  public void testAnnotationListType() {
    doAnnotationTest();
  }

  @Test
  public void testAnnotationTupleType() {
    doAnnotationTest();
  }

  @Test
  public void testAnnotationSameModuleClassNotImported() {
    doAnnotationTest();
  }

  @Test
  public void testAnnotationNotPossibleForStructuralType() {
    doNotPossibleAnnotationTest("{foo}");
  }

  @Test
  public void testAnnotationNotPossibleForNestedStructuralType() {
    doNotPossibleAnnotationTest("{foo}");
  }

  @Test
  public void testAnnotationNotPossibleForStructuralTypeInCallable() {
    doNotPossibleAnnotationTest("{foo}");
  }

  @Test
  public void testAnnotationCallableType() {
    doAnnotationTest();
  }

  @Test
  public void testAnnotationCallableTypeWithEmptyParameterList() {
    doAnnotationTest();
  }

  @Test
  public void testAnnotationCallableTypeWithPositionalOnlyParameters() {
    doAnnotationTest();
  }

  @Test
  public void testAnnotationCallableTypeInferredFromTypeHint() {
    doAnnotationTest();
  }

  @Test
  public void testAnnotationCallableTypeInferredFromFunctionWithIllegalSignature() {
    doAnnotationTest();
  }

  @Test
  public void testAnnotationTypingNamedTupleInOtherFile() {
    doMultiFileAnnotationTest();
  }

  @Test
  public void testAnnotationTypingNamedTupleClassInOtherFile() {
    doMultiFileAnnotationTest();
  }

  @Test
  public void testAnnotationTypingNamedTupleDirectInheritorInOtherFile() {
    doMultiFileAnnotationTest();
  }

  @Test
  public void testAnnotationTypeVarInOtherFile() {
    doMultiFileAnnotationTest();
  }

  @Test
  public void testAnnotationCollectionsNamedTupleInOtherFile() {
    doMultiFileAnnotationTest();
  }

  @Test
  public void testAnnotationCollectionsNamedTupleClassInOtherFile() {
    doMultiFileAnnotationTest();
  }

  @Test
  public void testConflictWithAnnotationFunctionTypeIntention() {
    doAnnotationTest();
  }

  // PY-28715
  @Test
  public void testAnnotationObjectForVariableWithUnknownType() {
    doAnnotationTest();
  }

  // PY-28772
  @Test
  public void testAnnotationGenericParametrizedWithAny() {
    doAnnotationTest();
  }

  // PY-28808
  @Test
  public void testAnnotationEmptyTupleType() {
    doAnnotationTest();
  }

  // PY-83066
  @Test
  public void testAnnotationLiteralEnumType() {
    doMultiFileAnnotationTest(LanguageLevel.getLatest());
  }

  // PY-46546
  @Test
  public void testAnnotationGenericBuiltinList() {
    doTest(LanguageLevel.getLatest());
  }

  // PY-46546
  @Test
  public void testAnnotationGenericBuiltinTuple() {
    doTest(LanguageLevel.getLatest());
  }

  // PY-76642
  @Test
  public void testAnnotationDeclaredTypedDict() {
    doMultiFileAnnotationTest();
  }

  // PY-76642
  @Test
  public void testAnnotationInferredTypedDict() {
    // builtin dict and "|" operator will be used
    doAnnotationTest();
  }

  // PY-76642
  @Test
  public void testAnnotationInferredTypedDictPre39() {
    // typing.Dict and typing.Union will be used
    doTest(LanguageLevel.PYTHON36);
  }

  @Test
  public void testAnnotationLiteralTypeWithIllegalHtmlCharacters() {
    doAnnotationTest();
  }

  // PY-85948
  @Test
  public void testSelfType() {
    doAnnotationTest();
  }

  // PY-76922
  @Test
  public void testIntersectionTypeIsNotDenotable() {
    doAnnotationTest();
  }

  private void doAnnotationTest() {
    doTest(LanguageLevel.getLatest());
  }

  private void doTypeCommentTest() {
    doTest(LanguageLevel.PYTHON27);
  }

  /** The intention reports that it cannot express {@code type} and leaves the file as it is. */
  private void doNotPossibleAnnotationTest(@NotNull String type) {
    PyIntentionTestFixture py = intention.get();
    CodeInsightTestFixture myFixture = py.getFixture();
    py.runWithLanguageLevel(LanguageLevel.getLatest(), () -> {
      myFixture.configureByFile(py.getTestName(true) + ".py");
      final IntentionAction action = myFixture.findSingleIntention(PyPsiBundle.message("INTN.NAME.add.type.hint.for.variable"));
      final String expectedMessage = PyPsiBundle.message("INTN.add.type.hint.for.variable.PEP484.incompatible.type", type);
      Throwable error = assertThrows(Throwable.class, () -> myFixture.launchAction(action));
      while (error instanceof TestLoggerFactory.TestLoggerAssertionError && error.getCause() != null) {
        error = error.getCause();
      }
      assertEquals(expectedMessage, error.getMessage());
      myFixture.checkResultByFile(py.getTestName(true) + "_after.py", true);
    });
  }

  private void doNegativeTest() {
    intention.get().runWithLanguageLevel(LanguageLevel.getLatest(), () -> intention.get().doNegativeTest(PyPsiBundle.message("INTN.NAME.add.type.hint.for.variable")));
  }

  public void doMultiFileAnnotationTest() {
    intention.get().runWithLanguageLevel(LanguageLevel.getLatest(), () -> doMultiFileTest(PyPsiBundle.message("INTN.NAME.add.type.hint.for.variable")));
  }

  public void doMultiFileAnnotationTest(LanguageLevel languageLevel) {
    intention.get().runWithLanguageLevel(languageLevel, () -> doMultiFileTest(PyPsiBundle.message("INTN.NAME.add.type.hint.for.variable")));
  }

  private void doMultiFileTest(@NotNull String hint) {
    CodeInsightTestFixture myFixture = intention.get().getFixture();
    myFixture.copyDirectoryToProject(intention.get().getTestName(false), "");
    myFixture.configureByFile("main.py");
    final IntentionAction intentionAction = myFixture.findSingleIntention(hint);
    assertNotNull(intentionAction);
    intention.get().assertSdkRootsNotParsed(myFixture.getFile());
    myFixture.launchAction(intentionAction);
    myFixture.checkResultByFile(intention.get().getTestName(false) + "/main_after.py", true);
  }

  private void doTest(@NotNull LanguageLevel languageLevel) {
    intention.get().doTest(PyPsiBundle.message("INTN.NAME.add.type.hint.for.variable"), languageLevel);
  }
}
