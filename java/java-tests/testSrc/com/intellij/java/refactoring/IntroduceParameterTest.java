// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.refactoring;

import com.intellij.codeInsight.CodeInsightFrontbackUtil;
import com.intellij.codeInsight.CodeInsightUtil;
import com.intellij.codeInspection.AnonymousCanBeLambdaInspection;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.SelectionModel;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiLocalVariable;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiTypes;
import com.intellij.refactoring.BaseRefactoringProcessor;
import com.intellij.refactoring.HelpID;
import com.intellij.refactoring.IntroduceParameterRefactoring;
import com.intellij.refactoring.JavaRefactoringSettings;
import com.intellij.refactoring.introduceField.ElementToWorkOn;
import com.intellij.refactoring.introduceParameter.IntroduceParameterHandler;
import com.intellij.refactoring.introduceParameter.IntroduceParameterProcessor;
import com.intellij.refactoring.introduceParameter.Util;
import com.intellij.refactoring.introduceVariable.IntroduceVariableBase;
import com.intellij.refactoring.util.occurrences.ExpressionOccurrenceManager;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.CommonJavaRefactoringUtil;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import org.jetbrains.annotations.NonNls;
import org.junit.jupiter.api.Test;

import java.lang.ref.Reference;
import java.util.List;
import java.util.Objects;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaTestDescriptor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestDataPath("$CONTENT_ROOT/testData")
@TestApplication
public class IntroduceParameterTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(lightJavaTestDescriptor(LanguageLevel.JDK_1_8));
  protected final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture =
    lightJavaCodeInsightFixture(projectFixture, "/java/java-tests/testData");

  @Test
  public void testNoUsages() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, false, false, false, false);
  }

  @Test
  public void testSimpleUsage() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, false, false, false, false);
  }

  @Test
  public void testMethodWithoutParams() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, false, false, false, false);
  }

  @Test
  public void testParameterSubstitution() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, false, false, false, false);
  }

  @Test
  public void testThisSubstitution() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, false, false, false, false);
  }

  @Test
  public void testThisSubstitutionInQualifier() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, false, false, false, false,
           "field <b><code>Test.i</code></b> is not accessible from method <b><code>XTest.n()</code></b>. " +
           "Value for introduced parameter in that method call will be incorrect.");
  }

  @Test
  public void testRemoveOverrideFromDelegated() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, false, false, false, true);
  }

  @Test
  public void testFieldAccess() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, false, false, false, false);
  }

  @Test
  public void testMethodAccess() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, false, false, false, false);
  }

  @Test
  public void testStaticFieldAccess() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, false, false, false, false);
  }

  @Test
  public void testFieldWithGetterReplacement() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_ALL, false, false, false, false);
  }

  @Test
  public void testFieldWithInaccessibleGetterReplacement() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, false, false, false);
  }

  @Test
  public void testWeirdQualifier() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, false, false, false);
  }

  @Test
  public void testSuperInExpression() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, false, false, false,
           "Parameter initializer contains <b><code>super</code></b>, but not all calls to method are in its class");
  }

  @Test
  public void testNull() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, false, false, false);
  }

  @Test
  public void testWeirdQualifierAndParameter() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, false, false, false);
  }

  @Test
  public void testImplicitSuperCall() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, false, false, false);
  }

  @Test
  public void testImplicitDefaultConstructor() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, false, false, false);
  }

  @Test
  public void testLocalVarDeclaration() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, false, false, false);
  }

  @Test
  public void testInternalSideEffect() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, false, false, false);
  }

  @Test
  public void testQualifiedNew() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, false, false, false);
  }

  @Test
  public void testAnonymousClass() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, false, false, false);
  }

  @Test
  public void testCollapseToLambda() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, false, false, false);
  }

  @Test
  public void testExpandMethodReference() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, false, false, false);
  }

  @Test
  public void testBareRefToVararg() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, true, false, false, false);
  }

  @Test
  public void testNewWithRefToVararg() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, true, false, false, false);
  }

  @Test
  public void testVarargMethodStricktlyCalled() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, true, false, false, false);
  }

  @Test
  public void testMethodCallRefToVararg() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, true, false, false, false);
  }

  @Test
  public void testSuperWithSideEffect() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, false, false, false,
           "Parameter initializer contains <b><code>super</code></b>, but not all calls to method are in its class");
  }

  @Test
  public void testConflictingField() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, true, false, false);
  }

  @Test
  public void testRecordGetterImpl() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    IdeaTestUtil.withLevel(myFixture.getModule(), LanguageLevel.JDK_16, () -> 
      doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, false, false, false, 
             "method <b><code>R.name()</code></b> will no longer be record component <b><code>name</code></b> getter"));
  }

  @Test
  public void testCanonicalConstructor() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    IdeaTestUtil.withLevel(myFixture.getModule(), LanguageLevel.JDK_16, () -> 
      doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, false, false, false, 
             "Constructor will no longer be canonical"));
  }

  @Test
  public void testParameterInFor() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("/refactoring/introduceParameter/beforeParameterInFor.java");
    myFixture.runInCommand(() -> {
      performForLocal(true, true, true, false, false);
      myFixture.checkResultByFile("/refactoring/introduceParameter/afterParameterInFor.java");
    });
  }

  @Test
  public void testParameterJavaDoc1() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, false, true, false);
  }

  @Test
  public void testParameterJavaDoc2() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, false, true, false);
  }

  @Test
  public void testParameterJavaDoc3() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, false, true, false);
  }

  @Test
  public void testParameterJavaDocBeforeVararg() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, false, true, false);
  }

  @Test
  public void testIncompleteVararg() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, true, false, true, false);
  }

  @Test
  public void testIncorrectScope() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, true, true, false);
  }

  @Test
  public void testExpectedType() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, false, true, false);
  }

  @Test
  public void testRemoveParameter() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, true, false, false, false);
  }

  @Test
  public void testRemoveParameterAfterVariable() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, true, false, false, false);
  }

  @Test
  public void testRemoveParameterInHierarchy() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, true, false, false, false);
  }

  @Test
  public void testRemoveParameterInHierarchy1() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, true, false, false, false);
  }

  @Test
  public void testRemoveParameterWithJavadoc() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, true, false, false, false);
  }

  @Test
  public void testVarargs() {   // IDEADEV-16828
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, false, false, false, false);
  }

  @Test
  public void testVarargs1() {   // IDEADEV-33555
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, true, false, false, false);
  }

  @Test
  public void testUseInInnerClass() {
    doTestThroughHandler();
  }

  @Test
  public void testLocalVarSelection() {
    doTestThroughHandler();
  }

  /** The handler in a unit test declares the parameter final only if it must be, whatever the remembered setting is. */
  @Test
  public void testHandlerIgnoresRememberedFinal() {
    JavaRefactoringSettings settings = JavaRefactoringSettings.getInstance();
    Boolean createFinals = settings.INTRODUCE_PARAMETER_CREATE_FINALS;
    settings.INTRODUCE_PARAMETER_CREATE_FINALS = true;
    try {
      doTestThroughHandler();
    }
    finally {
      settings.INTRODUCE_PARAMETER_CREATE_FINALS = createFinals;
    }
  }

  @Test
  public void testGenerateDelegate() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, false, false, false, true);
  }

  @Test
  public void testGenerateDelegateRemoveParameter() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, true, false, false, true);
  }

  @Test
  public void testGenerateDelegateNoArgs() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, false, false, false, true);
  }

  @Test
  public void testEnums() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, false, false, false, false);
  }

  @Test
  public void testMethodUsageInThisMethodInheritor() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, false, false, false, false);
  }

  @Test
  public void testGetterQualifier() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, false, false, false);
  }

  @Test
  public void testArrayInitializer() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, true, false, false, false);
  }

  @Test
  public void testIncompleteEnumDefinition() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, true, false, false, false,
           "Incomplete call(Root()): 2 parameters expected but only 0 found\n" +
           "Incomplete call(Root()): expected to delete the 1 parameter but only 0 parameters found");
  }

  @Test
  public void testStaticFieldWithGetterReplacement() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_ALL, true, false, true, false);
  }

  @Test
  public void testGenerateDelegateInSuperClass() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_ALL, true, true, true, true);
  }

  @Test
  public void testGenerateDelegateInSuperInterface() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_ALL, true, true, true, true);
  }

  @Test
  public void testReplaceAllAndDeleteUnused() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_ALL, true, false, true, false);
  }

  @Test
  public void testDiamond2Raw() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_ALL, true, false, true, false);
  }

  @Test
  public void testDiamondOccurrences() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    IdeaTestUtil.setModuleLanguageLevel(myFixture.getModule(), LanguageLevel.JDK_1_7, myFixture.getTestRootDisposable());
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_ALL, true, false, true, false);
  }

  @Test
  public void testPreserveDiamondOccurrences() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_ALL, true, false, true, false);
  }

  @Test
  public void testSubstituteTypeParams() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_ALL, true, false, true, false);
  }

  @Test
  public void testSubstituteTypeParamsInInheritor() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_ALL, true, false, true, false);
  }

  @Test
  public void testDelegateWithVarargs() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_ALL, true, false, true, true);
  }

  @Test
  public void testSelfReference() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_ALL, true, false, true, false);
  }

  @Test
  public void testSelfReferenceVarargs() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_ALL, true, false, true, false);
  }

  @Test
  public void testSelfReferenceVarargs1() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_ALL, true, false, true, false);
  }

  /** The caller gets the selected part of the polyadic expression with its own arguments for the parameters of the method. */
  @Test
  public void testPartOfPolyadicWithParameters() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, false, false, false, false);
  }

  @Test
  public void testRemovedVarargInRecursiveCall() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, true, false, false, false);
  }

  @Test
  public void testSimplifiedResultedType() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_ALL, true, false, true, false);
  }

  @Test
  public void testPackageReferenceShouldBeIgnored() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_ALL, true, false, true, false);
  }

  @Test
  public void testConflictingNameWithParameterToDelete() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_ALL, true, false, true, false);
  }

  @Test
  public void testWrapVarargsParameter() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_ALL, true, false, true, false);
  }

  @Test
  public void testCallerInAnotherFile() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyFileToProject("/refactoring/introduceParameter/before" + myFixture.getTestName(false) + "Caller.java", "Caller.java");
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, false, false, false, false);
    myFixture.checkResultByFile("Caller.java", "/refactoring/introduceParameter/after" + myFixture.getTestName(false) + "Caller.java", false);
  }

  @Test
  public void testReplaceOnlySelectedOccurrence() {
    doTest(IntroduceVariableBase.JavaReplaceChoice.NO, IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, false, false, false, false, null, false, null);
  }

  @Test
  public void testCollapseToLambdaOption() {
    doTest(IntroduceVariableBase.JavaReplaceChoice.ALL, IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE, false, false, false, false, null, true, null);
  }

  @Test
  public void testForcedType() {
    doTest(IntroduceVariableBase.JavaReplaceChoice.ALL, IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, false, false, false, false, null, false,
           "java.util.List<java.lang.String>");
  }

  /** The parameter goes into the super method, and the body of another overrider of it uses the parameters: the refactoring keeps them. */
  @Test
  public void testKeepParametersUsedByOverrider() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, true, true, false, false);
  }

  /** Another overrider names a removed parameter only in its Javadoc, which loses that tag: no conflict. */
  @Test
  public void testOverriderDocumentsRemovedParameter() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, true, true, false, false);
  }

  /** An overrider with type parameters of its own gets the parameter type in its own type parameters. */
  @Test
  public void testOverriderWithOwnTypeParameter() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, false, false, false, false);
  }

  /**
   * The parameter goes into the super method: the type of the expression of the overrider is written in the type parameters of each
   * class, the super class and the other overriders.
   */
  @Test
  public void testOverriderWithOwnTypeParameterInSuperMethod() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, false, true, false, false);
  }

  /** A call that resolves to the overrider of a generic method gets the type argument of the call in the initializer. */
  @Test
  public void testGenericMethodCalledThroughOverride() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, false, false, false, false);
  }

  /**
   * KTIJ-41775: the document of a copy of the file, which a background thread can change at any time, is not committed. The handler is
   * invoked on the expression, because the invocation on the editor commits all documents first.
   */
  @Test
  public void testUncommittedDocumentOfFileCopy() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText(
      "Test.java", "class Test { void foo() { System.out.println(<selection>42</selection>); } void bar() { foo(); } }");
    myFixture.runInCommand(() -> {
      boolean enabled = myFixture.getEditor().getSettings().isVariableInplaceRenameEnabled();
      myFixture.getEditor().getSettings().setVariableInplaceRenameEnabled(false);
      try {
        SelectionModel selection = myFixture.getEditor().getSelectionModel();
        PsiExpression expression =
          CodeInsightFrontbackUtil.findExpressionInRange(myFixture.getFile(), selection.getSelectionStart(), selection.getSelectionEnd());
        assertNotNull(expression);
        PsiFile copy = (PsiFile)myFixture.getFile().copy();
        Document copyDocument = copy.getViewProvider().getDocument();
        copyDocument.setText("class Copy {}");
        assertTrue(PsiDocumentManager.getInstance(myFixture.getProject()).isUncommited(copyDocument));

        new IntroduceParameterHandler().invoke(myFixture.getProject(), expression, myFixture.getEditor());

        PlatformTestUtil.dispatchAllEventsInIdeEventQueue(); // let all the invokeLater to pass through
        myFixture.checkResult("class Test { void foo(int anObject) { System.out.println(anObject); } void bar() { foo(42); } }");
        Reference.reachabilityFence(copy); // the document manager holds the uncommitted document weakly
      }
      finally {
        myFixture.getEditor().getSettings().setVariableInplaceRenameEnabled(enabled);
      }
    });
  }

  private void doTestThroughHandler() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("/refactoring/introduceParameter/before" + myFixture.getTestName(false) + ".java");
    myFixture.runInCommand(() -> {
      boolean enabled = true;
      try {
        myFixture.configureByFile("/refactoring/introduceParameter/before" + myFixture.getTestName(false) + ".java");
        enabled = myFixture.getEditor().getSettings().isVariableInplaceRenameEnabled();
        myFixture.getEditor().getSettings().setVariableInplaceRenameEnabled(false);
        new IntroduceParameterHandler().invoke(myFixture.getProject(), myFixture.getEditor(), myFixture.getFile(), DataContext.EMPTY_CONTEXT);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue(); // let all the invokeLater to pass through
        myFixture.checkResultByFile("/refactoring/introduceParameter/after" + myFixture.getTestName(false) + ".java");
      }
      finally {
        myFixture.getEditor().getSettings().setVariableInplaceRenameEnabled(enabled);
      }
    });
  }

  @Test
  public void testEnclosingWithParamDeletion() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("/refactoring/introduceParameter/before" + myFixture.getTestName(false) + ".java");
    myFixture.runInCommand(() -> {
      perform(IntroduceVariableBase.JavaReplaceChoice.ALL, 0, "anObject", false, true, true, false, 1, false);
      myFixture.checkResultByFile("/refactoring/introduceParameter/after" + myFixture.getTestName(false) + ".java");
    });
  }

  @Test
  public void testCodeDuplicates() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("/refactoring/introduceParameter/before" + myFixture.getTestName(false) + ".java");
    myFixture.runInCommand(() -> {
      perform(IntroduceVariableBase.JavaReplaceChoice.ALL, 0, "anObject", false, true, true, false, 0, true);
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
      myFixture.checkResultByFile("/refactoring/introduceParameter/after" + myFixture.getTestName(false) + ".java");
    });
  }

  @Test
  public void testCodeDuplicatesFromConstructor() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("/refactoring/introduceParameter/before" + myFixture.getTestName(false) + ".java");
    myFixture.runInCommand(() -> {
      perform(IntroduceVariableBase.JavaReplaceChoice.ALL, 0, "anObject", false, true, true, false, 0, true);
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
      myFixture.checkResultByFile("/refactoring/introduceParameter/after" + myFixture.getTestName(false) + ".java");
    });
  }
  
  @Test
  public void testIgnoreDuplicatesInConstructor() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("/refactoring/introduceParameter/before" + myFixture.getTestName(false) + ".java");
    myFixture.runInCommand(() -> {
      perform(IntroduceVariableBase.JavaReplaceChoice.ALL, 0, "i", false, false, true, false, 0, true);
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
      myFixture.checkResultByFile("/refactoring/introduceParameter/after" + myFixture.getTestName(false) + ".java");
    });
  }

  @Test
  public void testTypeAnnotation() {
    doTest(IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE, false, false, false, false);
  }

  private void doTest(int replaceFieldsWithGetters,
                      boolean removeUnusedParameters,
                      boolean searchForSuper,
                      boolean declareFinal,
                      boolean generateDelegate) {
    doTest(replaceFieldsWithGetters, removeUnusedParameters, searchForSuper, declareFinal, generateDelegate, null);
  }

  private void doTest(int replaceFieldsWithGetters,
                      boolean removeUnusedParameters,
                      boolean searchForSuper,
                      boolean declareFinal,
                      boolean generateDelegate,
                      String conflict) {
    doTest(IntroduceVariableBase.JavaReplaceChoice.ALL, replaceFieldsWithGetters, removeUnusedParameters, searchForSuper, declareFinal,
           generateDelegate, conflict, false, null);
  }

  private void doTest(IntroduceVariableBase.JavaReplaceChoice replaceChoice,
                      int replaceFieldsWithGetters,
                      boolean removeUnusedParameters,
                      boolean searchForSuper,
                      boolean declareFinal,
                      boolean generateDelegate,
                      String conflict,
                      boolean replaceWithLambda,
                      String forcedTypeText) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.runInCommand(() -> {
      boolean enabled = true;
      try {
        myFixture.configureByFile("/refactoring/introduceParameter/before" + myFixture.getTestName(false) + ".java");
        enabled = myFixture.getEditor().getSettings().isVariableInplaceRenameEnabled();
        myFixture.getEditor().getSettings().setVariableInplaceRenameEnabled(false);
        perform(replaceChoice, replaceFieldsWithGetters, "anObject", searchForSuper, declareFinal, removeUnusedParameters, generateDelegate, 0, false,
                replaceWithLambda, forcedTypeText);
        myFixture.checkResultByFile("/refactoring/introduceParameter/after" + myFixture.getTestName(false) + ".java");
        if (conflict != null) {
          fail("Conflict expected");
        }
      }
      catch (BaseRefactoringProcessor.ConflictsInTestsException e) {
        if (conflict == null) {
          throw e;
        }
        assertEquals(conflict, e.getMessage());
      } finally {
        myFixture.getEditor().getSettings().setVariableInplaceRenameEnabled(enabled);
      }
    });
  }

  /**
   * Runs the refactoring that {@code processor} is built for. A twin runs it on another engine.
   *
   * @param replaceDuplicates what the processor gives in {@code isReplaceDuplicates}, which another engine cannot call
   */
  protected void run(IntroduceParameterProcessor processor, boolean replaceDuplicates) {
    processor.run();
  }

  private boolean perform(IntroduceVariableBase.JavaReplaceChoice replaceAllOccurrences,
                          int replaceFieldsWithGetters,
                          @NonNls String parameterName,
                          boolean searchForSuper,
                          boolean declareFinal,
                          boolean removeUnusedParameters,
                          boolean generateDelegate,
                          int enclosingLevel,
                          boolean replaceDuplicates) {
    return perform(
      replaceAllOccurrences, replaceFieldsWithGetters, parameterName, searchForSuper, declareFinal,
      removeUnusedParameters, generateDelegate, enclosingLevel, replaceDuplicates, false, null
    );
  }

  private boolean perform(IntroduceVariableBase.JavaReplaceChoice replaceAllOccurrences,
                          int replaceFieldsWithGetters,
                          @NonNls String parameterName,
                          boolean searchForSuper,
                          boolean declareFinal,
                          boolean removeUnusedParameters,
                          boolean generateDelegate,
                          int enclosingLevel,
                          final boolean replaceDuplicates,
                          boolean replaceWithLambda,
                          String forcedTypeText) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    final ElementToWorkOn[] elementToWorkOn = new ElementToWorkOn[1];
    ElementToWorkOn.processElementToWorkOn(myFixture.getEditor(), myFixture.getFile(), "INtr param", HelpID.INTRODUCE_PARAMETER,
                                           new ElementToWorkOn.ElementsProcessor<>() {
                                             @Override
                                             public boolean accept(ElementToWorkOn el) {
                                               return true;
                                             }

                                             @Override
                                             public void pass(final ElementToWorkOn e) {
                                               if (e != null) {
                                                 elementToWorkOn[0] = e;
                                               }
                                             }
                                           });

    final PsiExpression expr = elementToWorkOn[0].getExpression();
    final PsiLocalVariable localVar = elementToWorkOn[0].getLocalVariable();

    PsiElement context = expr == null ? localVar : expr;
    PsiMethod method = Util.getContainingMethod(context);
    if (method == null) return false;

    final List<PsiMethod> methods = CommonJavaRefactoringUtil.getEnclosingMethods(method);
    assertTrue(methods.size() > enclosingLevel);
    method = methods.get(enclosingLevel);

    final PsiMethod methodToSearchFor;
    if (searchForSuper) {
      methodToSearchFor = method.findDeepestSuperMethods()[0];
    }
    else {
      methodToSearchFor = method;
    }
    PsiExpression[] occurrences;
    PsiExpression initializer;
    if (expr == null) {
      initializer = localVar.getInitializer();
      assertNotNull(initializer);
      occurrences = CodeInsightUtil.findReferenceExpressions(method, localVar);
    }
    else {
      initializer = expr;
      occurrences = new ExpressionOccurrenceManager(expr, method, null).findExpressionOccurrences();
    }
    IntArrayList parametersToRemove = removeUnusedParameters ? new IntArrayList(Util.findParametersToRemove(method, methodToSearchFor, initializer, occurrences))
                                                             : new IntArrayList();
    PsiType forcedType = forcedTypeText == null
                         ? null
                         : JavaPsiFacade.getElementFactory(myFixture.getProject()).createTypeFromText(forcedTypeText, method);
    IntroduceParameterProcessor processor = new IntroduceParameterProcessor(
      myFixture.getProject(), method, methodToSearchFor, initializer, expr, localVar, true, parameterName, replaceAllOccurrences,
      replaceFieldsWithGetters, declareFinal, generateDelegate, replaceWithLambda, forcedType, parametersToRemove
    ) {
      @Override
      protected boolean isReplaceDuplicates() {
        return replaceDuplicates;
      }
    };
    PsiType initializerType = initializer.getType();
    if (!replaceWithLambda && initializerType != null && initializerType != PsiTypes.nullType()) {
      PsiExpression lambda = AnonymousCanBeLambdaInspection.replaceAnonymousWithLambda(initializer, initializerType);
      if (lambda != null) {
        processor.setParameterInitializer(lambda);
      }
    }
    run(processor, replaceDuplicates);

    myFixture.getEditor().getSelectionModel().removeSelection();
    return true;
  }

  private void performForLocal(boolean searchForSuper,
                               boolean removeLocalVariable,
                               boolean replaceAllOccurrences,
                               boolean declareFinal,
                               boolean removeUnusedParameters) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    final int offset = myFixture.getEditor().getCaretModel().getOffset();
    final PsiElement element = Objects.requireNonNull(myFixture.getFile().findElementAt(offset)).getParent();
    assertInstanceOf(PsiLocalVariable.class, element);
    PsiMethod method = Util.getContainingMethod(element);
    final PsiMethod methodToSearchFor;
    if (searchForSuper) {
      PsiMethod[] deepestSuperMethods = method.findDeepestSuperMethods();
      methodToSearchFor = deepestSuperMethods.length > 0 ? deepestSuperMethods[0] : method;
    }
    else {
      methodToSearchFor = method;
    }
    assertNotNull(method);
    assertNotNull(methodToSearchFor);
    final PsiLocalVariable localVariable = (PsiLocalVariable)element;
    final PsiExpression parameterInitializer = localVariable.getInitializer();
    assertNotNull(parameterInitializer);
    IntArrayList parametersToRemove = removeUnusedParameters ? new IntArrayList(Util.findParametersToRemove(method, methodToSearchFor, parameterInitializer, null))
                                                              : new IntArrayList();

    IntroduceVariableBase.JavaReplaceChoice replaceChoice =
      replaceAllOccurrences ? IntroduceVariableBase.JavaReplaceChoice.ALL : IntroduceVariableBase.JavaReplaceChoice.NO;
    IntroduceParameterProcessor processor = new IntroduceParameterProcessor(
      myFixture.getProject(), method, methodToSearchFor, parameterInitializer, null, localVariable, removeLocalVariable,
      localVariable.getName(), replaceChoice, IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_INACCESSIBLE,
      declareFinal, false, false, null, parametersToRemove
    );
    run(processor, true);
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue(); // let all the invokeLater to pass through
  }
}
