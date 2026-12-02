// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.intellij.codeInsight.documentation.DocumentationManager;
import com.intellij.idea.TestFor;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.RecursionManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.documentation.PyDocumentationSettings;
import com.jetbrains.python.documentation.PythonDocumentationProvider;
import com.jetbrains.python.documentation.docstrings.DocStringFormat;
import com.jetbrains.python.fixtures.PyMarkedTestFixture;
import com.jetbrains.python.fixtures.PyProjectStructureTestUtilKt;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyDocStringOwner;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyStringLiteralExpression;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.psi.PyTypeParameter;
import com.jetbrains.python.psi.impl.PyBuiltinCache;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static com.jetbrains.python.fixtures.PyParameterInfoTestFixtures.pyMarkedFixture;
import static com.jetbrains.python.fixtures.PyTestFixture.fixme;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static com.jetbrains.python.psi.PyUtil.as;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author dcheryasov
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/quickdoc")
@Subsystems.QuickDocumentation
@Layers.Functional
public class Py3QuickDocTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyMarkedTestFixture> marked = pyMarkedFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/quickdoc/");

  private PythonDocumentationProvider myProvider;
  private DocStringFormat myFormat;

  @BeforeEach
  void setUp() {
    // the provider is stateless, can be reused, as in real life
    myProvider = new PythonDocumentationProvider();
    final PyDocumentationSettings documentationSettings = PyDocumentationSettings.getInstance(marked.get().getFixture().getModule());
    myFormat = documentationSettings.getFormat();
    documentationSettings.setFormat(DocStringFormat.PLAIN);
  }

  @AfterEach
  void tearDown() {
    final PyDocumentationSettings documentationSettings = PyDocumentationSettings.getInstance(marked.get().getFixture().getModule());
    documentationSettings.setFormat(myFormat);
  }

  private void checkByHTML(@NotNull String text) {
    PlatformTestUtil.assertSameLinesWithFile(marked.get().getTestDataPath() + marked.get().getTestName(false) + ".html", text);
  }

  private void checkRefDocPair() {
    Map<String, PsiElement> marks = marked.get().loadTest();
    assertEquals(2, marks.size());
    final PsiElement originalElement = marks.get("<the_doc>");
    PsiElement docElement = ReadAction.computeBlocking(() -> originalElement.getParent()); // ident -> expr
    assertTrue(docElement instanceof PyStringLiteralExpression);
    String stringValue = ReadAction.computeBlocking(() -> ((PyStringLiteralExpression)docElement).getStringValue());
    assertNotNull(stringValue);

    PsiElement referenceElement = ReadAction.computeBlocking(() -> marks.get("<the_ref>").getParent()); // ident -> expr
    final PyDocStringOwner docOwner = ReadAction.computeBlocking(() -> (PyDocStringOwner)referenceElement.getReference().resolve());
    assertNotNull(docOwner);
    ReadAction.runBlocking(() -> {
      assertEquals(docElement, docOwner.getDocStringExpression());

      checkByHTML(myProvider.generateDoc(docOwner, originalElement));
    });
  }

  private void checkHTMLOnly() {
    CodeInsightTestFixture myFixture = marked.get().getFixture();
    final Map<String, PsiElement> marks = marked.get().loadTest();
    final PsiElement originalElement = marks.get("<the_ref>");
    assertNotNull(originalElement, "<the_ref> marker is missing in test data");
    final DocumentationManager manager = DocumentationManager.getInstance(myFixture.getProject());
    final PsiElement target = ReadAction.computeBlocking(() -> manager.findTargetElement(myFixture.getEditor(),
                                                        originalElement.getTextOffset(),
                                                        myFixture.getFile(),
                                                        originalElement));
    ReadAction.runBlocking(() -> checkByHTML(myProvider.generateDoc(target, originalElement)));
  }

  private void checkHover() {
    Map<String, PsiElement> marks = marked.get().loadTest();
    final PsiElement originalElement = marks.get("<the_ref>");
    final PsiElement docOwner = ReadAction.computeBlocking(() -> originalElement.getParent().getReference().resolve());
    ReadAction.runBlocking(() -> checkByHTML(myProvider.getQuickNavigateInfo(docOwner, originalElement)));
  }

  @Test
  public void testDirectFunc() {
    checkRefDocPair();
  }

  @Test
  public void testIndented() {
    checkRefDocPair();
  }

  @Test
  public void testDirectClass() {
    checkRefDocPair();
  }

  @Test
  public void testClassConstructor() {
    checkRefDocPair();
  }

  @Test
  public void testClassUndocumentedConstructor() {
    checkHTMLOnly();
  }

  @Test
  public void testClassUndocumentedEmptyConstructor() {
    checkHTMLOnly();
  }

  @Test
  public void testCallFunc() {
    checkRefDocPair();
  }

  @Test
  public void testModule() {
    checkRefDocPair();
  }

  @Test
  public void testMethod() {
    checkRefDocPair();
  }

  // PY-3496
  @Test
  public void testVariable() {
    checkHTMLOnly();
  }

  @Test
  public void testInheritedMethod() {
    checkHTMLOnly();
  }

  @Test
  public void testInheritedMethodOfInnerClass() {
    checkHTMLOnly();
  }

  @Test
  public void testClassDocstringForConstructor() {
    checkHTMLOnly();
  }

  @Test
  public void testInnerClassDocstringForConstructor() {
    checkHTMLOnly();
  }

  @Test
  public void testAncestorClassDocstringForConstructor() {
    checkHTMLOnly();
  }

  @Test
  public void testAncestorInnerClassDocstringForConstructor() {
    checkHTMLOnly();
  }

  @Test
  public void testPropNewGetter() {
    checkHTMLOnly();
  }

  @Test
  public void testPropNewSetter() {
    checkHTMLOnly();
  }

  @Test
  public void testPropNewDeleter() {
    checkHTMLOnly();
  }

  @Test
  public void testPropOldGetter() {
    RecursionManager.assertOnRecursionPrevention(marked.get().getTestRootDisposable());
    checkHTMLOnly();
  }

  @Test
  public void testPropOldSetter() {
    checkHTMLOnly();
  }

  @Test
  public void testPropOldDeleter() {
    checkHTMLOnly();
  }

  @Test
  public void testPropNewDocstringOfGetter() {
    checkHTMLOnly();
  }

  @Test
  public void testPropOldDocParamOfPropertyCall() {
    checkHTMLOnly();
  }

  @Test
  public void testPropOldDocstringOfGetter() {
    checkHTMLOnly();
  }

  @Test
  public void testPropNewUndefinedSetter() {
    checkHTMLOnly();
  }

  @Test
  public void testPropOldUndefinedSetter() {
    checkHTMLOnly();
  }

  @Test
  public void testParam() {
    checkHTMLOnly();
  }

  @Test
  public void testParamOfInnerFunction() {
    checkHTMLOnly();
  }

  @Test
  public void testParamOfInnerClassMethod() {
    checkHTMLOnly();
  }

  @Test
  public void testParamOfFunctionInModuleWithIllegalName() {
    doMultiFileCheckByHTML("illegal name.py");
  }

  public void doMultiFileCheckByHTML(@NotNull String activeFilePath) {
    CodeInsightTestFixture myFixture = marked.get().getFixture();
    final Map<String, PsiElement> marks = marked.get().configureByFile(marked.get().getTestName(false) + "/" + activeFilePath);
    final PsiElement originalElement = marks.get("<the_ref>");
    final DocumentationManager manager = DocumentationManager.getInstance(myFixture.getProject());
    final PsiElement target = ReadAction.computeBlocking(() -> manager.findTargetElement(myFixture.getEditor(),
                                                        originalElement.getTextOffset(),
                                                        myFixture.getFile(),
                                                        originalElement));
    ReadAction.runBlocking(() -> checkByHTML(myProvider.generateDoc(target, originalElement)));
  }

  @TestFor(issues = "PY-66245")
  @Test
  public void testClassAttrOfFunctionResultFromOtherFile() {
    marked.get().getFixture().copyFileToProject(marked.get().getTestName(false) + "/mod.py", "mod.py");
    doMultiFileCheckByHTML("main.py");
  }

  @Test
  public void testParamOfLambda() {
    checkHTMLOnly();
  }

  @Test
  public void testInstanceAttr() {
    checkHTMLOnly();
  }

  @Test
  public void testClassAttr() {
    checkHTMLOnly();
  }

  @Test
  public void testHoverOverClass() {
    checkHover();
  }

  @Test
  public void testHoverOverFunction() {
    checkHover();
  }

  @Test
  public void testHoverOverMethod() {
    checkHover();
  }

  @Test
  public void testHoverOverParameter() {
    checkHover();
  }

  @Test
  public void testHoverOverControlFlowUnion() {
    checkHover();
  }

  @Test
  public void testReturnKeyword() {
    Map<String, PsiElement> marks = marked.get().loadTest();
    final PsiElement originalElement = marks.get("<the_ref>");
    ReadAction.runBlocking(() -> checkByHTML(myProvider.generateDoc(originalElement, originalElement)));
  }

  // PY-13422
  @Test
  public void testNumPyOnesDoc() {
    marked.get().getFixture().copyDirectoryToProject(marked.get().getTestName(false), "");
    checkHover();
  }

  // PY-17705
  @Test
  public void testOptionalParameterType() {
    checkHTMLOnly();
  }

  @Test
  public void testHomogeneousTuple() {
    checkHTMLOnly();
  }

  @Test
  public void testHeterogeneousTuple() {
    checkHTMLOnly();
  }

  @Test
  public void testUnknownTuple() {
    checkHTMLOnly();
  }

  @Test
  public void testTypeVars() {
    checkHTMLOnly();
  }

  // PY-28808
  @Test
  public void testEmptyTupleType() {
    checkHTMLOnly();
  }

  // PY-22730
  @Test
  public void testOptionalAndUnionTypesContainingTypeVars() {
    checkHTMLOnly();
  }

  // PY-22685
  @Test
  public void testBuiltinLen() {
    checkHTMLOnly();
  }

  @TestFor(issues = "PY-83660")
  @Test
  public void testDocstringOfImplementationBehindStub() {
    marked.get().getFixture().copyDirectoryToProject(marked.get().getTestName(false), "");
    checkHTMLOnly();
  }

  @Test
  public void testArgumentList() {
    CodeInsightTestFixture myFixture = marked.get().getFixture();
    Map<String, PsiElement> marks = marked.get().loadTest();
    final PsiElement originalElement = marks.get("<the_ref>");

    final PsiElement element = ReadAction.computeBlocking(() -> myProvider.getCustomDocumentationElement(myFixture.getEditor(), marked.get().getFile(), originalElement,
                                                                        myFixture.getEditor().getCaretModel().getOffset()));
    checkByHTML(ReadAction.computeBlocking(() -> myProvider.generateDoc(element, originalElement)));
  }

  @Test
  public void testNotArgumentList() {
    CodeInsightTestFixture myFixture = marked.get().getFixture();
    Map<String, PsiElement> marks = marked.get().loadTest();
    final PsiElement originalElement = marks.get("<the_ref>");

    final PsiElement element = ReadAction.computeBlocking(() -> myProvider.getCustomDocumentationElement(myFixture.getEditor(), marked.get().getFile(), originalElement,
                                                                        myFixture.getEditor().getCaretModel().getOffset()));
    assertNull(element);
  }

  @Test
  public void testDocstring() {
    CodeInsightTestFixture myFixture = marked.get().getFixture();
    Map<String, PsiElement> marks = marked.get().loadTest();
    final PsiElement originalElement = marks.get("<the_ref>");

    final PsiElement element = ReadAction.computeBlocking(() -> myProvider.getCustomDocumentationElement(myFixture.getEditor(), marked.get().getFile(), originalElement,
                                                                        myFixture.getEditor().getCaretModel().getOffset()));
    checkByHTML(ReadAction.computeBlocking(() -> myProvider.generateDoc(element, originalElement)));
  }

  @Test
  public void testReferenceToMethodQualifiedWithInstance() {
    final LanguageLevel languageLevel = PyProjectStructureTestUtilKt.findLanguageLevelForTests(marked.get().getFixture().getModule());

    marked.get().runWithAdditionalFileInLibDir(
      PyBuiltinCache.getBuiltinsFileName(languageLevel),
      """
        class list(object):
            def count(self, value): # real signature unknown; restored from __doc__
                ""\" L.count(value) -> integer -- return number of occurrences of value ""\"
                return 0""",
      (_) -> checkHTMLOnly()
    );
  }

  @Test
  public void testOneDecoratorFunction() {
    checkHTMLOnly();
  }

  @Test
  public void testHoverOverOneDecoratorFunction() {
    checkHover();
  }

  @Test
  public void testManyDecoratorsFunction() {
    checkHTMLOnly();
  }

  @Test
  public void testHoverOverManyDecoratorsFunction() {
    checkHover();
  }

  @Test
  public void testOneDecoratorClass() {
    checkHTMLOnly();
  }

  @Test
  public void testHoverOverOneDecoratorClass() {
    checkHover();
  }

  @Test
  public void testManyDecoratorsClass() {
    checkHTMLOnly();
  }

  @Test
  public void testHoverOverManyDecoratorsClass() {
    checkHover();
  }

  @Test
  public void testClassWithAllKindSuperClassExpressions() {
    checkHTMLOnly();
  }

  @Test
  public void testHoverOverClassWithAllKindSuperClassExpressions() {
    checkHover();
  }

  // PY-23247
  @Test
  public void testOverloads() {
    checkHTMLOnly();
  }

  // PY-23247
  @Test
  public void testHoverOverOverloads() {
    checkHover();
  }

  // PY-23247
  @Test
  public void testOverloadsAndImplementation() {
    checkHTMLOnly();
  }

  // PY-23247
  @Test
  public void testHoverOverOverloadsAndImplementation() {
    checkHover();
  }

  // PY-23247
  @Test
  public void testDocOnImplementationWithOverloads() {
    final PsiElement originalElement = marked.get().loadTest().get("<the_ref>");
    ReadAction.runBlocking(() -> checkByHTML(myProvider.generateDoc(originalElement.getParent(), originalElement)));
  }

  @Test
  public void testPlainTextDocstringsQuotesPlacementDoesntAffectFormatting() {
    marked.get().runWithDocStringFormat(DocStringFormat.PLAIN, () -> {
      final Map<String, PsiElement> map = marked.get().loadTest();
      final PsiElement inline = map.get("<ref1>");
      final String inlineDoc = ReadAction.computeBlocking(() -> myProvider.generateDoc(assertInstanceOf(PyFunction.class, inline.getParent()), inline));

      final PsiElement framed = map.get("<ref2>");
      final String framedDoc = ReadAction.computeBlocking(() -> myProvider.generateDoc(assertInstanceOf(PyFunction.class, framed.getParent()), framed));

      assertEquals(inlineDoc, framedDoc);
      checkByHTML(inlineDoc);
    });
  }

  // PY-14785
  @Test
  public void testMultilineAssignedValueForTarget() {
    checkHTMLOnly();
  }

  // PY-14785
  @Test
  public void testUnmatchedAssignedValueForTarget() {
    checkHTMLOnly();
  }

  // PY-14785
  @Test
  public void testSingleLineAssignedValueForTarget() {
    checkHTMLOnly();
  }

  // PY-42334
  @Test
  public void testTypeOfExplicitTypeAlias() {
    checkHTMLOnly();
  }

  // PY-29339
  @Test
  public void testAsyncFunctionTooltip() {
    checkHover();
  }

  @TestFor(issues="PY-88621")
  @Test
  public void testHoverOverFunctionWithTypeParameters() {
    checkHover();
  }

  @TestFor(issues="PY-88621")
  @Test
  public void testHoverOverClassWithTypeParameters() {
    checkHover();
  }

  // PY-29339
  @Test
  public void testAsyncFunctionQuickDoc() {
    checkHTMLOnly();
  }

  // PY-30103
  @Test
  public void testFunctionWrapping() {
    checkHTMLOnly();
  }

  // PY-30103
  @Test
  public void testSingleArgumentMethodNotWrapped() {
    checkHTMLOnly();
  }

  // PY-30103
  @Test
  public void testReturnTypeWrappedBecauseOfParameters() {
    checkHTMLOnly();
  }

  // PY-30103
  @Test
  public void testReturnTypeWrappedBecauseOfFunctionName() {
    checkHTMLOnly();
  }

  @Test
  public void testParamDescriptionOrder() {
    checkHTMLOnly();
  }

  @Test
  public void testParamDescriptionEmptyTags() {
    checkHTMLOnly();
  }

  @Test
  public void testParamDescriptionOnlyTypeTags() {
    checkHTMLOnly();
  }

  @Test
  public void testParamDescriptionInheritedMismatched() {
    checkHTMLOnly();
  }

  @Test
  public void testParamAndReturnValueDescriptionNoTagsRest() {
    checkHTMLOnly();
  }

  @Test
  public void testExceptionDescriptionRest() {
    checkHTMLOnly();
  }

  @Test
  public void testExceptionDescriptionGoogle() {
    checkHTMLOnly();
  }

  @Test
  public void testKeywordArgsDescriptionRest() {
    checkHTMLOnly();
  }

  @Test
  public void testKeywordArgsDescriptionGoogle() {
    checkHTMLOnly();
  }

  @Test
  public void testKeywordArgsDescriptionForMissingParameter() {
    checkHTMLOnly();
  }

  @Test
  public void testArgsKwargsTypes() {
    checkHTMLOnly();
  }

  @Test
  public void testExplicitlyAnnotatedSelfParamType() {
    checkHTMLOnly();
  }

  @Test
  public void testExplicitlyAnnotatedClsParamType() {
    checkHTMLOnly();
  }

  @Test
  public void testDocOnOverloadDefinition() {
    checkHTMLOnly();
  }

  @Test
  public void testPackage() {
    CodeInsightTestFixture myFixture = marked.get().getFixture();
    myFixture.copyDirectoryToProject(marked.get().getTestName(false), "");
    final VirtualFile file = myFixture.findFileInTempDir("pkg/__init__.py");
    final PyFile init = ReadAction.computeBlocking(() -> as(PsiManager.getInstance(myFixture.getProject()).findFile(file), PyFile.class));
    ReadAction.runBlocking(() -> checkByHTML(myProvider.generateDoc(init, init)));
  }

  @Test
  public void testSingleLetterInheritedDocstring() {
    checkHTMLOnly();
  }

  // PY-30432
  @Test
  public void testNoExternalDocumentationSection() {
    doMultiFileCheckByHTML("numpy.py");
  }

  // PY-31025
  @Test
  public void testGoogleDocstringWithReturnValueDescriptionWithoutType() {
    checkHTMLOnly();
  }

  // PY-31148
  @Test
  public void testSphinxDocstringWithCombinedParamTypeAndDescription() {
    checkHTMLOnly();
  }

  // PY-31033
  @Test
  public void testDefaultValues() {
    checkHTMLOnly();
  }

  // PY-31074
  @Test
  public void testClassDocumentationTakenFromConstructor() {
    checkHTMLOnly();
  }

  // PY-31862
  @Test
  public void testEscapedSummaryOfFunctionDocstringInQuickNavigationInfo() {
    checkHover();
  }

  // PY-31862
  @Test
  public void testEscapedSummaryOfClassDocstringInQuickNavigationInfo() {
    checkHover();
  }

  // PY-31862
  @Test
  public void testEscapedSummaryOfConstructorDocstringInQuickNavigationInfo() {
    checkHover();
  }

  // PY-35512
  @Test
  public void testPositionalOnlyParameters() {
    checkHover();
  }

  @Test
  public void testStandardCollectionTypesRenderedCapitalizedBefore39() {
    checkHTMLOnly();
  }

  // PY-42418
  @Test
  public void testStandardCollectionTypesRenderedWithOriginalCase() {
    checkHTMLOnly();
  }

  // PY-42418
  @Test
  public void testTupleTypeIsRenderedLowercased() {
    checkHTMLOnly();
  }

  // PY-52281
  @Test
  public void testElseInsideIfStatement() {
    checkHTMLOnly();
  }

  // PY-52281
  @Test
  public void testElseInsideForStatement() {
    checkHTMLOnly();
  }

  // PY-52281
  @Test
  public void testElseInsideTryExceptStatement() {
    checkHTMLOnly();
  }

  // PY-52281
  @Test
  public void testElseInsideWhileStatement() {
    checkHTMLOnly();
  }

  // PY-52281
  @Test
  public void testAsInsideWithStatement() {
    checkHTMLOnly();
  }

  // PY-52281
  @Test
  public void testAsInsideImportStatement() {
    checkHTMLOnly();
  }

  // PY-52281
  @Test
  public void testAsInsideExceptStatement() {
    checkHTMLOnly();
  }

  // PY-52281
  @Test
  public void testFromInsideImportStatement() {
    checkHTMLOnly();
  }

  // PY-52281
  @Test
  public void testFromInsideYieldStatement() {
    checkHTMLOnly();
  }

  // PY-52281
  @Test
  public void testFromInsideRaiseStatement() {
    checkHTMLOnly();
  }

  // PY-52281
  @Test
  public void testInInsideForStatement() {
    checkHTMLOnly();
  }

  // PY-52281
  @Test
  public void testInInsideIfStatement() {
    checkHTMLOnly();
  }

  // PY-43035
  @Test
  public void testMultilineReturnSectionGoogle() {
    checkHTMLOnly();
  }

  // PY-43035
  @Test
  public void testMultilineReturnSectionNumpy() {
    checkHTMLOnly();
  }

  // PY-55521
  @Test
  public void testTargetExpressionInsideTypeDeclaration() {
    checkHTMLOnly();
  }

  // PY-33341
  @Test
  public void testClassAndInstanceAttributesInOneSectionGoogle() {
    checkHTMLOnly();
  }

  // PY-33341
  @Test
  public void testClassAndInstanceAttributesInOneSectionNumpy() {
    checkHTMLOnly();
  }

  // PY-33341
  @Test
  public void testClassAndInstanceAttributesInOneSectionRest() {
    marked.get().runWithDocStringFormat(DocStringFormat.REST, () -> checkHTMLOnly());
  }

  // PY-33341
  @Test
  public void testAttributesOrderGoogle() {
    checkHTMLOnly();
  }

  // PY-33341
  @Test
  public void testClassAndInstanceAttributesWithSameNameNotDuplicatedGoogle() {
    checkHTMLOnly();
  }

  // PY-33341
  @Test
  public void testInheritedAttributesGoogle() {
    checkHTMLOnly();
  }

  // PY-33341
  @Test
  public void testAttributesDescriptionFromClassDocstringGoogle() {
    checkHTMLOnly();
  }

  // PY-33341
  @Test
  public void testArgsDescriptionFromClassAndInitNotMixedGoogle() {
    checkHTMLOnly();
  }

  // PY-33341
  @Test
  public void testArgsDescriptionFromClassDocstringGoogle() {
    checkHTMLOnly();
  }

  // PY-33341
  @Test
  public void testArgsFromInitNotTakenInClassDocstringGoogle() {
    checkHTMLOnly();
  }

  // PY-33341
  @Test
  public void testArgsInClassDocGoogle() {
    checkHTMLOnly();
  }

  // PY-33341
  @Test
  public void testInitEmptyDocstringOverClassDocstringGoogle() {
    checkHTMLOnly();
  }

  // PY-33341
  @Test
  public void testAttributeDescriptionEmptyGoogle() {
    checkHTMLOnly();
  }

  // PY-56416
  @Test
  public void testInstanceAttributeDescriptionFromClassDocstringGoogle() {
    checkHTMLOnly();
  }

  // PY-56416
  @Test
  public void testClassAttributeDescriptionFromClassDocstringGoogle() {
    checkHTMLOnly();
  }

  // PY-56416
  @Test
  public void testClassAttributeDescriptionFromClassDocstringRest() {
    checkHTMLOnly();
  }

  // PY-56416
  @Test
  public void testInstanceAttributeDescriptionFromClassDocstringRest() {
    checkHTMLOnly();
  }

  // PY-56416
  @Test
  public void testAttributeDocsNotMixed() {
    checkHTMLOnly();
  }

  // PY-28900
  @Test
  public void testParameterDescriptionFromClassDocstringGoogle() {
    checkHTMLOnly();
  }

  // PY-28900
  @Test
  public void testParameterDescriptionFromInitDocstringOverClassDocstringGoogle() {
    checkHTMLOnly();
  }

  // PY-49935
  @Test
  public void testConcatenateInReturn() {
    checkHTMLOnly();
  }

  // PY-49935
  @Test
  public void testConcatenateInParam() {
    checkHTMLOnly();
  }

  // PY-49935
  @Test
  public void testConcatenateSeveralFirstParamInParam() {
    checkHTMLOnly();
  }

  // PY-49935
  @Test
  public void testConcatenateInGeneric() {
    checkHTMLOnly();
  }

  // PY-49935
  @Test
  public void testSeveralParamSpecs() {
    checkHTMLOnly();
  }

  // PY-53104
  @Test
  public void testSelf() {
    checkHTMLOnly();
  }

  // PY-53104
  @Test
  public void testTypingExtensionsSelf() {
    checkHTMLOnly();
  }

  // PY-64074
  @Test
  public void testTypeParameter() {
    checkHTMLOnly();
  }

  // PY-87075
  @Test
  public void testTypeParameter_variance_with_default() {
    checkHTMLOnly();
  }

  // PY-87075
  @Test
  public void testTypeParameter_variance_inv() {
    checkHTMLOnly();
  }

  // PY-87075
  @Test
  public void testTypeParameter_variance_co() {
    checkHTMLOnly();
  }

  // PY-87075
  @Test
  public void testTypeParameter_variance_contra() {
    checkHTMLOnly();
  }

  // PY-87075
  @Test
  public void testTypeParameter_variance_not_affected_1() {
    checkHTMLOnly();
  }

  // PY-87075
  @Test
  public void testTypeParameter_variance_not_affected_2() {
    checkHTMLOnly();
  }

  // PY-87075
  @Test
  public void testTypeParameter_variance_on_its_declaration() {
    checkHTMLOnly();
  }

  // PY-87075
  @Test
  public void testTypeVar_variance_co() {
    checkHTMLOnly();
  }

  // PY-87075
  @Test
  public void testTypeVar_variance_contra() {
    checkHTMLOnly();
  }

  // PY-87075
  @Test
  public void testTypeVar_variance_inv() {
    checkHTMLOnly();
  }

  // PY-87075
  @Test
  public void testTypeVar_variance_in_init() {
    checkHTMLOnly();
  }

  // PY-87075
  @Test
  public void testTypeVar_variance_not_affected_1() {
    checkHTMLOnly();
  }

  // PY-87075
  @Test
  public void testTypeVar_variance_not_affected_2() {
    checkHTMLOnly();
  }

  @TestFor(issues = "PY-88277")
  @Test
  public void testType_variable_tuple() {
    checkHTMLOnly();
  }

  @TestFor(issues = "PY-88277")
  @Test
  public void testParameter_specification() {
    checkHTMLOnly();
  }

  // PY-64074
  @Test
  public void testTypeKeyword() {
    checkHTMLOnly();
  }

  // PY-64074
  @Test
  public void testTypeAliasStatement() {
    checkHTMLOnly();
  }

  // PY-78119
  @Test
  public void testNeverType() {
    checkHTMLOnly();
  }

  // PY-23067
  @Test
  public void testFunctoolsWraps() {
    checkHTMLOnly();
  }

  @Test
  public void testExplicitCallableParameterListRendering() {
    checkHTMLOnly();
  }

  @Test
  public void testInferredCallableParameterListRendering() {
    checkHTMLOnly();
  }

  // PY-77171
  @Test
  public void testImplicitResolve() {
    checkHTMLOnly();
  }

  // PY-38169
  @Test
  public void testUnderscoreCollectionsAbcSymbolRealOrigin() {
    marked.get().runWithAdditionalFileInLibDir("_collections_abc.py", "class Mapping: ...", ignored -> {
      checkHTMLOnly();
    });
  }

  @TestFor(issues = "PY-90908")
  @Test
  public void testCollectionsAbcCallableRealOrigin() {
    marked.get().runWithAdditionalFileInLibDir("_collections_abc.py", "class Callable: ...", ignored -> {
      final Map<String, PsiElement> marks = marked.get().configureByFileText("""
        from collections.abc import Callable

        f: <the_ref>Callable
        """, "a.py", PyMarkedTestFixture.MARKER);
      final PsiElement originalElement = marks.get("<the_ref>");
      final PsiElement target = ReadAction.computeBlocking(() -> originalElement.getParent().getReference().resolve());
      final String doc = ReadAction.computeBlocking(() -> myProvider.generateDoc(target, originalElement));
      assertNotNull(doc);
      assertTrue(doc.contains("psi_element://#module#_collections_abc"), "The module of the doc is _collections_abc:\n" + doc);
    });
  }

  // PY-76922
  @Test
  public void testIntersectionType() {
    checkHTMLOnly();
  }

  @TestFor(issues = "PY-92710")
  @Test
  public void testAnnotatedDocTextShownForParameter() {
    final Map<String, PsiElement> marks = marked.get().configureByFileText("""
      from typing import Annotated
      from typing_extensions import Doc


      def f(x: Annotated[int, Doc("The count of items.")]) -> None:
          \"""Summary.\"""


      <the_ref>f(1)
      """, "a.py", PyMarkedTestFixture.MARKER);
    final PsiElement originalElement = marks.get("<the_ref>");
    final PsiElement target = ReadAction.computeBlocking(() -> originalElement.getParent().getReference().resolve());
    final String doc = ReadAction.computeBlocking(() -> myProvider.generateDoc(target, originalElement));
    assertNotNull(doc);
    fixme("PY-92710", AssertionError.class, "The Doc text of 'x' is shown", () ->
      assertTrue(doc.contains("The count of items."), "The Doc text of 'x' is shown:\n" + doc)
    );
  }

  // PY-85799
  @Test
  public void testPyiStubFallbackForTargetExpression() {
    CodeInsightTestFixture myFixture = marked.get().getFixture();
    myFixture.copyDirectoryToProject(marked.get().getTestName(false), "");
    myFixture.configureByText("test.py", "");

    VirtualFile virtualFile = myFixture.findFileInTempDir("pkg/mod.py");
    assertNotNull(virtualFile);
    PyFile modPy = ReadAction.computeBlocking(() -> as(PsiManager.getInstance(myFixture.getProject()).findFile(virtualFile), PyFile.class));
    assertNotNull(modPy);

    PyTargetExpression aliasTarget = ReadAction.computeBlocking(() -> modPy.findTopLevelAttribute("alias"));
    assertNotNull(aliasTarget);

    String doc = ReadAction.computeBlocking(() -> myProvider.generateDoc(aliasTarget, aliasTarget));
    assertNotNull(doc);
    assertTrue(doc.contains("Key"), "Should resolve to function documentation from .pyi");
    assertTrue(doc.contains("Assigned to"), "Should have 'Assigned to' section");
  }

  @TestFor(issues = "PY-92948")
  @Test
  public void testTargetWithoutOriginalElement() {
    PyFile file = (PyFile)marked.get().getFixture().configureByText("a.py", "answer: int = 42\n");
    PyTargetExpression target = ReadAction.computeBlocking(() -> file.findTopLevelAttribute("answer"));
    assertNotNull(target);

    String doc = ReadAction.computeBlocking(() -> myProvider.generateDoc(target, null));
    assertNotNull(doc);
    assertEquals(ReadAction.computeBlocking(() -> myProvider.generateDoc(target, target.getNameIdentifier())), doc);
  }

  @TestFor(issues = "PY-92948")
  @Test
  public void testTypeParameterWithoutOriginalElement() {
    // `T` is only returned, so its inferred variance is covariant, and the documentation shows it.
    PsiFile file = marked.get().getFixture().configureByText("a.py", """
      class Box[T]:
          def get(self) -> T: ...
      """);
    PyTypeParameter typeParameter = PsiTreeUtil.findChildOfType(file, PyTypeParameter.class);
    assertNotNull(typeParameter);

    String doc = ReadAction.computeBlocking(() -> myProvider.generateDoc(typeParameter, null));
    assertNotNull(doc);
    assertTrue(doc.contains("out"), doc);
    assertEquals(ReadAction.computeBlocking(() -> myProvider.generateDoc(typeParameter, typeParameter.getNameIdentifier())), doc);
  }

}
