// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.codeInsight.CodeInsightSettings;
import com.intellij.codeInsight.completion.impl.CamelHumpMatcher;
import com.intellij.codeInsight.lookup.Lookup;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupElementPresentation;
import com.intellij.codeInsight.lookup.LookupElementRenderer;
import com.intellij.idea.TestFor;
import com.intellij.openapi.application.AccessToken;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.LoggedErrorProcessor;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.fixtures.TestLookupElementPresentation;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.formatter.PyCodeStyleSettings;
import com.jetbrains.python.inspections.PyMethodParametersInspection;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.types.PyNamedTupleType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.jetbrains.python.fixtures.PyTestFixture.fixme;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/completion")
@Subsystems.CodeCompletion
@Layers.Functional
public class Py3CompletionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/completion");

  @Test
  public void testPropertyDecorator() {
    doTest();
  }

  @Test
  public void testPropertyAfterAccessor() {  // PY-5951
    doTest();
  }

  @Test
  public void testNamedTuple() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = py.get().getTestName(true);
    myFixture.configureByFile(testName + ".py");
    myFixture.completeBasic();
    final List<String> strings = myFixture.getLookupElementStrings();
    assertNotNull(strings);
    assertTrue(strings.contains("lat"));
    assertTrue(strings.contains("long"));
  }

  @Test
  public void testNamedTupleBaseClass() {
    doTest();
  }

  @TestFor(issues = "PY-88569")
  @Test
  public void testWalrusVariableFromImportCompletion() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject(py.get().getTestName(true), "");
    myFixture.configureByFile("a.py");
    myFixture.completeBasic();
    final List<String> strings = myFixture.getLookupElementStrings();
    assertNotNull(strings);
    assertThat(strings).contains("d", "y");
    assertThat(strings).doesNotContain("x");
  }

  @TestFor(issues = "PY-88569")
  @Test
  public void testWalrusVariableQualifiedCompletion() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject(py.get().getTestName(true), "");
    myFixture.configureByFile("a.py");
    myFixture.completeBasic();
    final List<String> strings = myFixture.getLookupElementStrings();
    assertNotNull(strings);
    assertThat(strings).contains("d", "y");
    assertThat(strings).doesNotContain("x");
  }

  // PY-13157
  @Test
  public void testMetaClass() {
    doTestByText("""
                   class C(meta<caret>):
                       pass
                   """);
    py.get().getFixture().checkResult("""
                            class C(metaclass=):
                                pass
                            """);
  }

  private void doTest() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    CamelHumpMatcher.forceStartMatching(py.get().getTestRootDisposable());
    final String testName = py.get().getTestName(true);
    myFixture.configureByFile(testName + ".py");
    myFixture.completeBasic();
    myFixture.checkResultByFile(testName + ".after.py");
  }

  private void doTabTest() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile(py.get().getTestName(true) + ".py");
    myFixture.completeBasic();
    EdtTestUtil.runInEdtAndWait(() -> myFixture.finishLookup(Lookup.REPLACE_SELECT_CHAR));
    myFixture.checkResultByFile(py.get().getTestName(true) + ".after.py");
  }

  public void doNegativeTest() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = py.get().getTestName(true);
    myFixture.configureByFile(testName + ".py");
    LookupElement[] variants = myFixture.completeBasic();
    assertNotNull(variants, "Expected no completion variants, but one item was auto-completed");
    assertThat(variants).isEmpty();
  }

  private void doMultiFileTest() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject(py.get().getTestName(true), "");
    myFixture.configureByFile("a.py");
    myFixture.completeBasic();
    myFixture.checkResultByFile(py.get().getTestName(true) + "/a.after.py");
  }

  protected void doMultiFileTest(@NotNull List<String> sourceRoots) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject(py.get().getTestName(true), "");
    final Module module = myFixture.getModule();
    for (String root : sourceRoots) {
      PsiTestUtil.addSourceRoot(module, myFixture.findFileInTempDir(root));
    }
    try {
      myFixture.configureByFile("a.py");
      myFixture.completeBasic();
      myFixture.checkResultByFile(py.get().getTestName(true) + "/a.after.py");
    }
    finally {
      for (String root : sourceRoots) {
        PsiTestUtil.removeSourceRoot(module, myFixture.findFileInTempDir(root));
      }
    }
  }

  @Nullable
  private List<String> doTestByText(@NotNull String text) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText(PythonFileType.INSTANCE, text);
    myFixture.completeBasic();
    return myFixture.getLookupElementStrings();
  }

  // PY-4073
  @Test
  public void testSpecialFunctionAttributesPy3() {
    List<String> suggested = doTestByText("def func(): pass; func.func_<caret>");
    assertNotNull(suggested);
    assertThat(suggested).isEmpty();

    suggested = doTestByText("def func(): pass; func.__<caret>");
    assertNotNull(suggested);
    assertThat(suggested).contains("__defaults__", "__globals__", "__closure__", "__code__", "__name__", "__doc__", "__dict__", "__module__");
    assertThat(suggested).contains("__annotations__", "__kwdefaults__");
  }

  // PY-7375
  @Test
  public void testImportNamespacePackage() {
    doMultiFileTest();
  }

  // PY-5422
  @Test
  public void testImportQualifiedNamespacePackage() {
    doMultiFileTest();
  }

  // PY-6477
  @Test
  public void testFromQualifiedNamespacePackageImport() {
    doMultiFileTest();
  }

  @Test
  public void testImportNestedQualifiedNamespacePackage() {
    doMultiFileTest();
  }

  // PY-7376
  @Test
  public void testRelativeFromImportInNamespacePackage() {
    doMultiFileTestInsideNamespacePackage();
  }

  // PY-7376
  @Test
  public void testRelativeFromImportInNamespacePackage2() {
    doMultiFileTestInsideNamespacePackage();
  }

  private void doMultiFileTestInsideNamespacePackage() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject(py.get().getTestName(true), "");
    myFixture.configureByFile("nspkg1/a.py");
    myFixture.completeBasic();
    myFixture.checkResultByFile(py.get().getTestName(true) + "/nspkg1/a.after.py");
  }

  // PY-14385
  @Test
  public void testNotImportedSubmodulesOfNamespacePackage() {
    doMultiFileTest();
  }

  // PY-15390
  @Test
  public void testMatMul() {
    doTest();
  }

  // PY-11214
  @Test
  public void testDunderNext() {
    doTest();
  }

  @Test
  public void testAsync() {
    List<String> suggested = doTestByText("asy<caret>");
    assertNotNull(suggested);
    assertThat(suggested).contains("async", "async def", "async with", "async for");
  }

  @Test
  public void testAwait() {
    doTest();
  }

  // PY-17828
  @Test
  public void testDunderPrepare() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = py.get().getTestName(true);
    myFixture.configureByFile(testName + ".py");
    EdtTestUtil.runInEdtAndWait(() -> myFixture.completeBasicAllCarets(null));
    myFixture.checkResultByFile(testName + ".after.py");
  }

  // PY-17828
  // TODO: do we need this?
  @Disabled
  public void ignore_testDunderPrepareHonourInspectionSettings() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyMethodParametersInspection.class);

    final String testName = py.get().getTestName(true);
    myFixture.configureByFile(testName + ".py");
    myFixture.completeBasicAllCarets(null);
    myFixture.checkResultByFile(testName + ".after.py");
  }

  // PY-20279
  @Test
  public void testImplicitDunderClass() {
    final List<String> inClassMethod = doTestByText("""
                                                      class First:
                                                          def foo(self):
                                                              print(__cl<caret>)""");
    assertNotNull(inClassMethod);
    assertThat(inClassMethod).contains(PyNames.__CLASS__);

    final List<String> inStaticMethod = doTestByText("""
                                                       class First:
                                                           @staticmethod
                                                           def foo():
                                                               print(__cl<caret>)""");
    assertNotNull(inStaticMethod);
    assertThat(inStaticMethod).contains(PyNames.__CLASS__);

    assertThat(doTestByText("class First:\n" +
                                   "    print(__cl<caret>)")).isNullOrEmpty();

    assertThat(doTestByText("def abc():\n" +
                                   "    print(__cl<caret>)")).isNullOrEmpty();
  }

  // PY-11208
  @Test
  public void testMockPatchObject1() {
    doMultiFileTest();
  }

  // PY-11208
  @Test
  public void testMockPatchObject2() {
    doMultiFileTest();
  }

  // PY-21060
  @Test
  public void testGenericTypeInheritor() {
    doTest();
  }

  // PY-19702
  @Test
  public void testMetaclassAttributeOnDefinition() {
    final List<String> suggested = doTestByText("""
                                                  class Meta(type):
                                                      def __init__(self, what, bases, dict):
                                                          self.meta_attr = "attr"
                                                          super().__init__(what, bases, dict)
                                                  class A(metaclass=Meta):
                                                      pass
                                                  print(A.<caret>)""");

    assertNotNull(suggested);
    assertThat(suggested).contains("meta_attr");
  }

  // PY-19702
  @Test
  public void testMetaclassAttributeOnInstance() {
    final List<String> suggested = doTestByText("""
                                                  class Meta(type):
                                                      def __init__(self, what, bases, dict):
                                                          self.meta_attr = "attr"
                                                          super().__init__(what, bases, dict)
                                                  class A(metaclass=Meta):
                                                      pass
                                                  print(A().<caret>)""");

    assertNotNull(suggested);
    assertThat(suggested).contains("meta_attr");
  }

  @Test
  public void testMetaclassMethodOnDefinition() {
    final List<String> suggested = doTestByText("""
                                                  class Meta(type):
                                                      def meta_method(cls):
                                                          pass
                                                  class A(metaclass=Meta):
                                                      pass
                                                  print(A.<caret>)""");

    assertNotNull(suggested);
    assertThat(suggested).contains("meta_method");
  }

  @Test
  public void testMetaclassMethodOnInstance() {
    final List<String> suggested = doTestByText("""
                                                  class Meta(type):
                                                      def meta_method(cls):
                                                          pass
                                                  class A(metaclass=Meta):
                                                      pass
                                                  print(A().<caret>)""");

    assertNotNull(suggested);
    assertThat(suggested).doesNotContain("meta_method");
  }

  // PY-27398
  @Test
  public void testDataclassPostInit() {
    doMultiFileTest();
  }

  // PY-27398
  @Test
  public void testDataclassWithInitVarPostInit() {
    doMultiFileTest();
  }

  // PY-78008
  @Test
  public void testDataclassWithInheritedInitVarPostInit() {
    doMultiFileTest();
  }

  // PY-27398
  @Test
  public void testDataclassPostInitNoInit() {
    doMultiFileTest();
  }

  // PY-26354
  @Test
  public void testAttrsPostInit() {
    py.get().runWithAdditionalClassEntryInSdkRoots(
      "../packages",
      () -> {
        doTestByText(
          """
            import attr

            @attr.s
            class C:
                x = attr.ib()
                y = attr.ib(init=False)

                def __attrs_<caret>"""
        );

        py.get().getFixture().checkResult(
          """
            import attr

            @attr.s
            class C:
                x = attr.ib()
                y = attr.ib(init=False)

                def __attrs_post_init__(self):"""
        );
      }
    );
  }

  // PY-26354
  @Test
  public void testAttrsPostInitNoInit() {
    py.get().runWithAdditionalClassEntryInSdkRoots(
      "../packages",
      () -> assertThat(doTestByText(
          """
            import attr

            @attr.s(init=False)
            class C:
                x = attr.ib()
                y = attr.ib(init=False)

                def __attrs_<caret>"""
        )).isEmpty()
    );
  }

  // PY-26354
  @Test
  public void testAttrsValidatorParameters() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    py.get().runWithAdditionalClassEntryInSdkRoots(
      "../packages",
      () -> {
        final String testName = py.get().getTestName(true);
        myFixture.configureByFile(testName + ".py");
        EdtTestUtil.runInEdtAndWait(() -> myFixture.completeBasicAllCarets(null));
        myFixture.checkResultByFile(testName + ".after.py");
      }
    );
  }

  // PY-55691
  @Test
  public void testAttrsClassMembersProvider() {
    py.get().runWithAdditionalClassEntryInSdkRoots(
      "../packages",
      () -> {
        doTestByText(
          """
             import attrs
             
             @attrs.define
             class User:
                 password: str
             
             User().__at<caret>"""
        );

        py.get().getFixture().checkResult(
          """
             import attrs
             
             @attrs.define
             class User:
                 password: str
             
             User().__attrs_attrs__"""
        );
      }
    );
  }

  //PY-28332
  @Test
  public void testImportNamespacePackageInMultipleRoots() {
    doMultiFileTest(Arrays.asList("root1/src", "root2/src"));
  }

  //PY-28332
  @Test
  public void testImportNamespacePackageInMultipleRoots2() {
    doMultiFileTest(Arrays.asList("root1/src", "root2/src"));
  }

  // PY-27148
  @Test
  public void testNamedTupleSpecial() {
    py.get().runWithLanguageLevel(
      LanguageLevel.PYTHON37,
      () -> {
        final List<String> suggested = doTestByText("""
                                                      from collections import namedtuple
                                                      class Cat1(namedtuple("Cat", "name age")):
                                                          pass
                                                      c1 = Cat1("name", 5)
                                                      c1.<caret>""");
        assertNotNull(suggested);
        assertThat(suggested).containsAll(PyNamedTupleType.getSpecialAttributes(LanguageLevel.PYTHON37));
      }
    );
  }

  // PY-33254, PY-12339, PY-40834
  @Test
  public void testTypedParameterStringPath() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject(py.get().getTestName(true), "");
    myFixture.configureByFile("a.py");
    EdtTestUtil.runInEdtAndWait(() -> myFixture.completeBasicAllCarets(null));
    myFixture.checkResultByFile(py.get().getTestName(true) + "/a.after.py");
  }

  // PY-42700
  @Test
  public void testFStringLikeCompletionInOrdinaryStringLiterals() {
    doTest();
  }

  // PY-42700
  @Test
  public void testFStringLikeCompletionPreservesParenthesesForCallables() {
    doTest();
  }

  // PY-42700
  @Test
  public void testFStringLikeCompletionNotAvailableBefore36() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON35, this::doNegativeTest);
  }

  // PY-42700
  @Test
  public void testFStringLikeCompletionNotAvailableInByteLiterals() {
    doNegativeTest();
  }

  // PY-42700
  @Test
  public void testFStringLikeCompletionNotAvailableInUnicodeLiterals() {
    doNegativeTest();
  }

  // PY-42700
  @Test
  public void testFStringLikeCompletionNotAvailableInStrFormatCalls() {
    doNegativeTest();
  }

  // PY-42700
  @Test
  public void testFStringLikeCompletionNotAvailableAfterEscapedOpeningBrace() {
    doNegativeTest();
  }

  // PY-42700
  @Test
  public void testFStringLikeCompletionAvailableAfterOpeningBraceFollowingEscapedOne() {
    doTest();
  }

  // PY-42700
  @Test
  public void testFStringLikeCompletionDoesNotDuplicateClosingBrace() {
    doTest();
  }

  // PY-42700
  @Test
  public void testFStringLikeCompletionOnMultipleCaretsDoesNotDuplicatePrefix() {
    doTest();
  }

  // PY-42700
  @Test
  public void testFStringLikeCompletionDoesNotWorkInStringWithInjections() {
    doNegativeTest();
  }

  // EA-232631
  @Test
  public void testFStringLikeCompletionNotAvailableInStringElementsInSyntacticallyIllegalPosition() {
    doNegativeTest();
  }

  // PY-45459
  @Test
  public void testFStringLikeCompletionAvailableRightAfterOpeningBrace() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile(py.get().getTestName(true) + ".py");
    LookupElement[] variants = myFixture.completeBasic();
    assertNotNull(variants);
    assertTrue(variants.length > 0);
    assertTrue(ContainerUtil.exists(variants, v -> v.getLookupString().equals("my_expr")));
  }

  // PY-46178
  @Test
  public void testFStringLikeCompletionInsideUrl() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = py.get().getTestName(true);
    myFixture.configureByFile(testName + ".py");
    myFixture.completeBasic();
    assertThat(myFixture.getLookupElementStrings()).contains("city");
  }

  // PY-48665
  @Test
  public void testFStringLikeCompletionNotAvailableInLiteralPatterns() {
    doNegativeTest();
  }

  // PY-80850
  @Test
  public void testFStringLikeCompletionAddsTPrefixWhereTemplateStringIsExpectedAsArgument() {
    doTest();
  }

  // PY-80850
  @Test
  public void testFStringLikeCompletionAddsTPrefixWhereTemplateStringIsExpectedAsKeywordArgument() {
    doTest();
  }

  // PY-80850
  @Test
  public void testFStringLikeCompletionAddsTPrefixWhereTemplateStringIsExpectedAsPositionalVarargArgument() {
    doTest();
  }


  // PY-80850
  @Test
  public void testFStringLikeCompletionAddsTPrefixWhereTemplateStringIsExpectedAsKeywordVarargArgument() {
    doTest();
  }

  // PY-80850
  @Test
  public void testFStringLikeCompletionAddsTPrefixWhereTemplateStringIsExpectedAsAssignedValue() {
    doTest();
  }

  // PY-80850
  @Test
  public void testFStringLikeCompletionAddsTPrefixWhereTemplateStringIsExpectedAsAssignedValueWithUnpacking() {
    doTest();
  }

  // PY-85706
  @Test
  public void testFStringLikeCompletionDoesNotAddTPrefixInsideUnresolvedFunctionCalls() {
    doTest();
  }
    
  // PY-46056
  @Test
  public void testImportCompletionHintForSameDirectoryModuleInOrdinaryPackage() {
    doTestVariantTypeText("ordinaryPackage/sample.py", "logging", "");
  }

  // PY-46056
  @Test
  public void testImportCompletionHintForSameDirectoryModuleInPlainDirectory() {
    doTestVariantTypeText("plainDirectory/sample.py", "logging", "plainDirectory");
  }

  // PY-46056
  @Test
  public void testFromImportCompletionHintForSameDirectoryModuleInOrdinaryPackage() {
    doTestVariantTypeText("ordinaryPackage/sample.py", "logging", "");
  }

  // PY-46056
  @Test
  public void testFromImportCompletionHintForSameDirectoryModuleInPlainDirectory() {
    doTestVariantTypeText("plainDirectory/sample.py", "logging", "plainDirectory");
  }

  private void doTestVariantTypeText(@NotNull String entryFilePath, @NotNull String variantName, @Nullable String typeText) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject(py.get().getTestName(true), "");
    myFixture.configureByFile(entryFilePath);
    LookupElement[] variants = myFixture.completeBasic();
    assertNotNull(variants);
    LookupElement lookupElement = ContainerUtil.find(variants, v -> v.getLookupString().equals(variantName));
    assertNotNull(lookupElement);
    LookupElementPresentation presentation = LookupElementPresentation.renderElement(lookupElement);
    //noinspection unchecked
    LookupElementRenderer<LookupElement> expensiveRenderer = (LookupElementRenderer<LookupElement>)lookupElement.getExpensiveRenderer();
    if (expensiveRenderer != null) {
      ReadAction.runBlocking(() -> expensiveRenderer.renderElement(lookupElement, presentation));
    }
    assertEquals(typeText, presentation.getTypeText());
  }

  // PY-46054
  @Test
  public void testFromImportFromSameDirectoryModule() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject(py.get().getTestName(true), "");
    myFixture.configureByFile("foo_bar/sample.py");
    myFixture.completeBasic();
    myFixture.checkResultByFile(py.get().getTestName(true) + "/foo_bar/sample.after.py");
  }

  // PY-49156
  @Test
  public void testHaveCompletionVariantsForOsPath() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile(py.get().getTestName(true) + ".py");
    LookupElement[] variants = myFixture.completeBasic();
    assertNotNull(variants);
    assertTrue(variants.length > 0);
    assertTrue(ContainerUtil.exists(variants, v -> v.getLookupString().equals("join")));
  }

  // PY-48012
  @Test
  public void testInstanceAttributesSuggestedForKeywordPatterns() {
    doTest();
  }

  // PY-48012
  @Test
  public void testClassAttributesSuggestedForKeywordPatterns() {
    doTest();
  }

  // PY-48012
  @Test
  public void testInheritedAttributesSuggestedForKeywordPatterns() {
    doTest();
  }

  // PY-48012
  @Test
  public void testPropertiesSuggestedForKeywordPatterns() {
    doTest();
  }

  // PY-48012
  @Test
  public void testExistingKeywordPattern() {
    doTest();
  }

  // PY-48012
  @Test
  public void testEqualSignRenderedInKeywordPatternVariant() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile(py.get().getTestName(true) + ".py");
    LookupElement[] variants = myFixture.completeBasic();
    assertNotNull(variants);
    TestLookupElementPresentation presentation = new TestLookupElementPresentation();
    LookupElement attrVariant = ContainerUtil.find(variants, v -> v.getLookupString().equals("attr="));
    assertNotNull(attrVariant);
    attrVariant.renderElement(presentation);
    assertTrue(presentation.getItemText().endsWith("="));
  }

  // PY-48012
  @Test
  public void testTabCompletionOverridesEqualSignInKeywordPattern() {
    doTabTest();
  }

  // PY-48012
  @Test
  public void testInnerClassesNotSuggestedForKeywordPatterns() {
    doNegativeTest();
  }

  // PY-48012
  @Test
  public void testMethodsNotSuggestedForKeywordPatterns() {
    doNegativeTest();
  }

  // PY-48012
  @Test
  public void testSpecialAttributesNotSuggestedForKeywordPatterns() {
    doNegativeTest();
  }

  // PY-48012
  @Test
  public void testClassPrivateAttributesNotSuggestedForKeywordPatterns() {
    doNegativeTest();
  }

  // EA-404000
  @Test
  public void testUnresolvedClassPatternLeadsToNothingSuggestedForKeywordPatterns() {
    doNegativeTest();
  }

  // PY-48012
  @Test
  public void testAttributesOfDataclassSuggestedForKeywordPatterns() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = py.get().getTestName(true);
    myFixture.configureByFile(testName + ".py");
    myFixture.completeBasic();
    List<String> variants = myFixture.getLookupElementStrings();
    assertThat(variants).contains("count=", "name=");
  }

  // PY-48012
  @Test
  public void testAttributesOfNamedTupleSuggestedForKeywordPatterns() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = py.get().getTestName(true);
    myFixture.configureByFile(testName + ".py");
    myFixture.completeBasic();
    List<String> variants = myFixture.getLookupElementStrings();
    assertThat(variants).contains("count=", "name=");
  }

  // PY-48012
  @Test
  public void testSpacesAroundEqualSignForKeywordPatternsIfEnabled() {
    getPythonCodeStyleSettings().SPACE_AROUND_EQ_IN_KEYWORD_ARGUMENT = true;
    doTest();
  }

  // PY-48012
  @Test
  public void testTabCompletionOverridesSpacesAroundEqualSignInKeywordPatternIfEnabled() {
    getPythonCodeStyleSettings().SPACE_AROUND_EQ_IN_KEYWORD_ARGUMENT = true;
    doTabTest();
  }

  // PY-53104
  @Test
  public void testOnSelf() {
    doTestVariants("foo", "bar");
  }

  // PY-53104
  @Test
  public void testOnListSelf() {
    doTestVariants("foo", "bar");
  }

  // PY-53104
  @Test
  public void testOnListSelfInNestedClass() {
    doTestVariants("foo", "bar");
  }

  // PY-53104
  @Test
  public void testOnSelfInsideClassFunction() {
    doTestVariants("x", "foo");
  }

  // PY-53104
  @Test
  public void testOnSelfInsideClassFunctionNestedFunction() {
    doTestVariants("x", "foo");
  }

  // PY-55044
  @Test
  public void testTypedDictKwargsParameter() {
    List<String> suggested = doTestByText("""
      from typing import TypedDict, Unpack
      class Movie(TypedDict):
          name: str
          year: int
      def foo(**x: Unpack[Movie]):
          x['<caret>']""");
    assertThat(suggested).containsExactlyInAnyOrder("name", "year");
  }

  // PY-55044
  @Test
  public void testTypedDictKwargsArgument() {
    List<String> suggested = doTestByText("""
      from typing import TypedDict, Unpack
      class Movie(TypedDict):
          name: str
          year: int
      def foo(**x: Unpack[Movie]):
          pass
      foo(<caret>)""");
    assertThat(suggested).contains("name=", "year=");
  }

  // PY-73246
  @Test
  public void testSquareBracketsInsertedAfterImportedParameterizedTypesFromTypingInsideTypeHints() {
    doMultiFileTest();
  }
  
  // PY-73246
  @Test
  public void testSquareBracketsInsertedAfterImportedGenericClassesInsideTypeHints() {
    doMultiFileTest();
  }

  // PY-73246
  @Test
  public void testSquareBracketsNotInsertedAfterImportedGenericClassesOutsideTypeHints() {
    doMultiFileTest();
  }

  // PY-73246
  @Test
  public void testSquareBracketsInsertedAfterBuiltinGenericTypesInsideTypeHints() {
    doMultiFileTest();
  }

  // PY-73246
  @Test
  public void testSquareBracketsInsertedAfterBuiltinGenericTypesInsideTypeComments() {
    doMultiFileTest();
  }
  
  // PY-73246
  @Test
  public void testSquareBracketsInsertedAfterBuiltinGenericTypesInsideOldStyleTypeAliases() {
    doMultiFileTest();
  }

  // PY-73246
  @Test
  public void testSquareBracketsInsertedAfterBuiltinGenericTypesInsideNewStyleTypeAliases() {
    doMultiFileTest();
  }

  // PY-73246
  @Test
  public void testSquareBracketsNotInsertedAfterAlreadyParameterizedGenericInsideTypeHints() {
    doMultiFileTest();
  }

  // PY-74116
  @Test
  public void testParenthesesAreNotInsertedAfterNamesDefinedAsFunctionsInTypingPy() {
    py.get().runWithAdditionalFileInLibDir("typing.py", """
      def TypedDict(typename, fields=None, /, *, total=True, **kwargs):
          ...
      """, ignored -> {
      doTest();
    });
  }

  // PY-62208
  @Test
  public void testImportableFunctionsFromTypingSuggestedInsideTypeHints() {
    py.get().runWithAdditionalFileInLibDir("typing.py", """
      def Final(self, parameters):
          ...
      """, ignored -> {
      doTest();
    });
  }

  // PY-62208
  @Test
  public void testImportableVariablesFromTypingSuggestedInsideTypeHints() {
    py.get().runWithAdditionalFileInLibDir("typing.py", """
      Tuple = _TupleType(tuple, -1, inst=False, name='Tuple')
      """, ignored -> {
      doTest();
    });
  }

  // PY-81420
  @Test
  public void testTypeVarDefaultType() {
    final List<String> suggested =
      doTestByText("""
                     from typing import TypeVar, Generic
                     T = TypeVar('T', default=str)
                     class Test(Generic[T]):
                        def foo(self, x: T):
                            x.<caret>
                     """);
    assertNotNull(suggested);
    assertThat(suggested).contains("find", "join");
  }

  // PY-81420
  @Test
  public void testTypeVarDefaultTypeNewSyntax() {
    py.get().runWithLanguageLevel(
      LanguageLevel.PYTHON312,
      () -> {
        final List<String> suggestedNew =
          doTestByText("""
                     class Test[T = str]:
                         def foo(self, x: T):
                             x.<caret>
                     """);
        assertNotNull(suggestedNew);
        assertThat(suggestedNew).contains("find", "join");
      }
    );
  }

  @Test
  public void testImportNestedBinarySubModule() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testDir = py.get().getTestName(true);
    py.get().runWithAdditionalClassEntryInSdkRoots(testDir + "/site-packages", () -> {
      py.get().runWithAdditionalClassEntryInSdkRoots(testDir + "/python_stubs", () -> {
        for (String fileName : List.of("import_binary",
                                       "from_import_binary",
                                       "import_attribute_from_binary",
                                       "import_and_reference_binary")) {
          myFixture.configureByFile("%s/%s.py".formatted(testDir, fileName));
          myFixture.completeBasic();
          myFixture.checkResultByFile("%s/%s.after.py".formatted(testDir, fileName));
        }
      });
    });
  }

  @Test
  public void testImportNestedBinarySubModuleNoInitPy() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testDir = py.get().getTestName(true);
    py.get().runWithAdditionalClassEntryInSdkRoots(testDir + "/site-packages", () -> {
      py.get().runWithAdditionalClassEntryInSdkRoots(testDir + "/python_stubs", () -> {
        for (String fileName : List.of("import_binary",
                                       "from_import_binary",
                                       "import_attribute_from_binary",
                                       "import_and_reference_binary")) {
          myFixture.configureByFile("%s/%s.py".formatted(testDir, fileName));
          myFixture.completeBasic();
          myFixture.checkResultByFile("%s/%s.after.py".formatted(testDir, fileName));
        }
      });
    });
  }

  @TestFor(issues = "PY-79283")
  @Test
  public void testImportClassFromAttribute() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText("mod.py", """
      class Class:
          unique_attribute = 1
      
          def __init__(self):
              self.unique_attribute_instance = 2
      """);
    doTestByText("Class.uniq<caret>");
    myFixture.checkResult(
      """
        from mod import Class
        
        Class.unique_attribute"""
    );
  }

  @TestFor(issues = "PY-79283")
  @Test
  public void testImportClassFromMethod() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText("mod.py", """
      class Class:
          def unique_method(self): ...
      """);
    doTestByText("Class.uniq<caret>");
    myFixture.checkResult(
      """
        from mod import Class
        
        Class.unique_method()"""
    );
  }

  @TestFor(issues = "PY-79283")
  @Test
  public void testImportClassFromInnerClass() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText("mod.py", """
      class Class:
          class UniqueClass: ...
      """);
    doTestByText("Class.Uniq<caret>");
    myFixture.checkResult(
      """
        from mod import Class
        
        Class.UniqueClass"""
    );
  }

  // PY-88016
  @Test
  public void testQualifyClassAttributeViaExistingModuleImport() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText("mod.py", """
      class Class:
          unique_attribute = 1
      """);
    doTestByText("""
      import mod

      Class.uniq<caret>""");
    myFixture.checkResult("""
      import mod

      mod.Class.unique_attribute""");
  }

  // PY-88016
  @Test
  public void testQualifyClassAttributeViaExistingAliasedModuleImport() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText("mod.py", """
      class Class:
          unique_attribute = 1
      """);
    doTestByText("""
      import mod as m

      Class.uniq<caret>""");
    myFixture.checkResult("""
      import mod as m

      m.Class.unique_attribute""");
  }

  // PY-88016
  @Test
  public void testQualifyNestedClassAttributeViaExistingModuleImport() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText("mod.py", """
      class Outer:
          class Inner:
              unique_attribute = 1
      """);
    doTestByText("""
      import mod

      Inner.uniq<caret>""");
    myFixture.checkResult("""
      import mod

      mod.Outer.Inner.unique_attribute""");
  }

  @TestFor(issues = "PY-90275")
  @Test
  public void testDunderCallMethod() {
    doTestByText("""
      class A:
          def __call<caret>
      """);
    py.get().getFixture().checkResult("""
      class A:
          def __call__(self, *args, **kwargs):
      """);
  }

  @TestFor(issues = "PY-90275")
  @Test
  public void testDunderOperatorMethodFromType() {
    // `__or__` / `__ror__` are declared on `type`, but they are ordinary operator dunders and must still be suggested in
    // ordinary classes (unlike metaclass-only dunders such as `__prepare__`).
    doTestByText("""
      class A:
          def __or<caret>
      """);
    py.get().getFixture().checkResult("""
      class A:
          def __or__(self, other):
      """);
  }

  // PY-88016
  @Test
  public void testQualifyClassAttributeViaExistingFromImport() {
    doMultiFileTest();
  }

  @TestFor(issues = "PY-92746")
  @Test
  public void testMembersOfClassGuessedFromUnknownQualifierName() {
    List<String> suggested = doTestByText("""
      class Foo:
          bar = 1

          def baz(self): ...

      foo.<caret>""");
    assertNotNull(suggested);
    assertThat(suggested).contains("bar", "baz");
  }

  @TestFor(issues = "PY-92746")
  @Test
  public void testMemberGuessedFromUnknownQualifierNameInKeywordArgumentValue() {
    List<String> errors = new CopyOnWriteArrayList<>();
    LoggedErrorProcessor errorCollector = new LoggedErrorProcessor() {
      @Override
      public @NotNull Set<Action> processError(@NotNull String category,
                                               @NotNull String message,
                                               String @NotNull [] details,
                                               @Nullable Throwable t) {
        errors.add(message);
        return Action.NONE;
      }
    };
    List<String> suggested = CodeInsightSettings.runWithTemporarySettings(settings -> {
      settings.AUTOCOMPLETE_ON_CODE_COMPLETION = false;
      try (AccessToken ignored = LoggedErrorProcessor.executeWith(errorCollector)) {
        return doTestByText("""
          class Foo:
              bar = 1

          def f(bar): ...

          f(bar=foo.<caret>)""");
      }
    });
    fixme("PY-92746", AssertionError.class, "Null string for object", () -> {
      assertTrue(errors.isEmpty(), "Logged errors: " + errors);
      assertNotNull(suggested);
      assertThat(suggested).contains("bar");
    });
  }

  private void doTestVariants(String @NotNull ... expected) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = py.get().getTestName(true);
    myFixture.configureByFile(testName + ".py");
    myFixture.completeBasic();
    List<String> variants = myFixture.getLookupElementStrings();
    assertThat(variants).contains(expected);
  }

  private @NotNull PyCodeStyleSettings getPythonCodeStyleSettings() {
    return py.get().getCodeStyleSettings().getCustomSettings(PyCodeStyleSettings.class);
  }

  @Test
  public void testDataclassConstructorKeywordArgumentCompletion() {
    doTestByText("""
      from dataclasses import dataclass

      @dataclass
      class Test:
          param: int

      Test(par<caret>)
      """);
    py.get().getFixture().checkResult("""
      from dataclasses import dataclass

      @dataclass
      class Test:
          param: int

      Test(param=)
      """);
  }
}
