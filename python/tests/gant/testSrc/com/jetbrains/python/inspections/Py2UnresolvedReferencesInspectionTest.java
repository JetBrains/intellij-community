// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.idea.TestFor;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.xdebugger.impl.XSourcePositionImpl;
import com.jetbrains.python.PyBundle;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.debugger.PyDebugSupportUtils;
import com.jetbrains.python.fixtures.PyInspectionTestFixture;
import com.jetbrains.python.inspections.unresolvedReference.PyUnresolvedReferencesInspection;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.impl.PyExpressionCodeFragmentImpl;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixture.assertNotParsed;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * legacy suite. use `PyCodeInsightTestCase` suites instead
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyUnresolvedReferencesInspection")
@Subsystems.Inspections
@Layers.Functional
public class Py2UnresolvedReferencesInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture, LanguageLevel.PYTHON27);
  private final TestFixture<PyInspectionTestFixture> inspectionFixture =
    pyInspectionFixture(moduleFixture, PyUnresolvedReferencesInspection.class);

  @Test
  public void testSelfReference() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testUnresolvedImport() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testStaticMethodParameter() {  // PY-663
    inspectionFixture.get().doTest();
  }

  @Test
  public void testOverridesGetAttr() {  // PY-574
    inspectionFixture.get().doTest();
  }

  @Test
  public void testUndeclaredAttrAssign() {  // PY-906
    inspectionFixture.get().doTest();
  }

  // PY-10397
  @Test
  public void testOwnSlots() {
    inspectionFixture.get().doTest();
  }

  // PY-5939
  // PY-29229
  @Test
  public void testSlotsAndInheritance() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testSlotsWithDict() {
    inspectionFixture.get().doTest();
  }

  // PY-18422
  @Test
  public void testSlotsAndClassAttr() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testMro() {  // PY-3989
    inspectionFixture.get().doTest();
  }

  @Test
  public void testHasattrGuard() { // PY-2309
    inspectionFixture.get().doTest();
  }

  @Test
  public void testOperators() {
    inspectionFixture.get().doTest();
  }

  // PY-2308
  @Test
  public void testTypeAssertions() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testUnresolvedImportedModule() {  // PY-2075
    inspectionFixture.get().doTest();
  }

  @Test
  public void testSuperType() {  // PY-2320
    inspectionFixture.get().doTest();
  }

  @Test
  public void testImportFunction() {  // PY-1896
    inspectionFixture.get().doTest();
  }

  @Test
  public void testSuperclassAsLocal() {  // PY-5427
    inspectionFixture.get().doTest();
  }

  @Test
  public void testImportToContainingFile() {  // PY-4372
    inspectionFixture.get().doMultiFileTest("p1/m1.py");
  }

  @Test
  public void testFromImportToContainingFile() {  // PY-4371
    inspectionFixture.get().doMultiFileTest("p1/m1.py");
  }

  @Test
  public void testPropertyType() {  // PY-5915
    inspectionFixture.get().doTest();
  }

  // PY-6316
  @Test
  public void testNestedComprehensions() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testCompoundDunderAll() {  // PY-6370
    inspectionFixture.get().doTest();
  }

  @Test
  public void testFromPackageImportBuiltin() {
    inspectionFixture.get().doMultiFileTest("a.py");
  }

  // PY-2813
  @Test
  public void testNamespacePackageAttributes() {
    inspectionFixture.get().doMultiFileTest("a.py");
  }

  // PY-6548
  @Test
  public void testDocstring() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testIvarInDocstring() {
    inspectionFixture.get().doTest();
  }

  // PY-6634
  @Test
  public void testModuleAttribute() {
    inspectionFixture.get().doTest();
  }

  // PY-4748
  // TODO Re-enable once PY-61093 is fixed
  public void _testStubAssignment() {
    inspectionFixture.get().doMultiFileTest("a.py");
  }

  // PY-7022
  @Test
  public void testReturnedQualifiedReferenceUnionType() {
    inspectionFixture.get().doMultiFileTest("a.py");
  }

  // PY-7032
  @Test
  public void testDocstringArgsAndKwargs() {
    inspectionFixture.get().doTest();
  }

  // PY-7136
  @Test
  public void testUnusedImportWithClassAttributeReassignment() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testGetattrAttribute() {
    inspectionFixture.get().doTest();
  }

  // PY-7173
  @Test
  public void testDecoratedFunction() {
    inspectionFixture.get().doTest();
  }

  // PY-7173
  @Test
  public void testDecoratedClass() {
    inspectionFixture.get().doTest();
  }

  // PY-7043
  @Test
  public void testDunderPackage() {
    inspectionFixture.get().doTest();
  }

  // PY-7214
  @Test
  public void testBuiltinDerivedClassAttribute() {
    inspectionFixture.get().doTest();
  }

  // PY-7244
  @Test
  public void testAttributesOfGenerics() {
    inspectionFixture.get().doTest();
  }

  // PY-5995
  @Test
  public void testClassInClassBody() {
    inspectionFixture.get().doTest();
  }

  // PY-7315
  @Test
  public void testImportUsedInDocString() {
    inspectionFixture.get().doTest();
  }

  // PY-6745
  @Test
  public void testQualNameAttribute() {
    inspectionFixture.get().runWithLanguageLevel(LanguageLevel.PYTHON34, () -> inspectionFixture.get().doTest());
  }

  // PY-7389
  @Test
  public void testComprehensionScope27() {
    inspectionFixture.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> inspectionFixture.get().doTest());
  }

  // PY-7389
  @Test
  public void testComprehensionScope33() {
    inspectionFixture.get().runWithLanguageLevel(LanguageLevel.PYTHON34, () -> inspectionFixture.get().doTest());
  }

  // PY-7516
  @Test
  public void testComprehensionInParameterValue() {
    inspectionFixture.get().doTest();
  }

  // PY-6617
  @Test
  public void testAugAssignmentDefinedInOuterScope() {
    inspectionFixture.get().doTest();
  }

  // PY-7301
  @Test
  public void testUnresolvedBaseClass() {
    inspectionFixture.get().doTest();
  }

  // PY-5427
  @Test
  public void testBaseClassAssignment() {
    inspectionFixture.get().doTest();
  }

  // PY-4600
  @Test
  public void testDynamicAttrsAnnotation() {
    inspectionFixture.get().doTest();
  }

  // PY-8063
  @Test
  public void testAddForListComprehension() {
    inspectionFixture.get().doTest();
  }

  // PY-7805
  @Test
  public void testUnderscoredBuiltin() {
    inspectionFixture.get().doTest();
  }

  // PY-9493
  @Test
  public void testSuperObjectNew() {
    inspectionFixture.get().doTest();
  }

  // PY-7823
  @Test
  public void testUnresolvedTopLevelInit() {
    inspectionFixture.get().doTest();
  }

  // PY-7694
  @Test
  public void testNegativeAssertType() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testNegativeIf() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testDateTodayReturnType() {
    inspectionFixture.get().doMultiFileTest("a.py");
  }

  @Test
  public void testObjectNewAttributes() {
    inspectionFixture.get().doTest();
  }

  // PY-10006
  @Test
  public void testUnresolvedUnreachable() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testNullReferenceInIncompleteImport() {
    inspectionFixture.get().doMultiFileTest("a.py");
  }

  // PY-10893
  @Test
  public void testCustomNewReturnInAnotherModule() {
    inspectionFixture.get().doMultiFileTest("a.py");
  }

  @Test
  public void testBytesIOMethods() {
    inspectionFixture.get().doTest();
  }

  // PY-18322
  @Test
  public void testFileMethods() {
    inspectionFixture.get().doTest();
  }

  // PY-10977
  @Test
  public void testContextManagerSubclass() {
    inspectionFixture.get().doTest();
  }

  // PY-11413
  @Test
  public void testReturnSelfInSuperClass() {
    inspectionFixture.get().doTest();
  }

  // PY-6955
  @Test
  public void testUnusedUnresolvedModuleImported() {
    inspectionFixture.get().doTest();
  }

  // PY-6955
  @Test
  public void testUnusedUnresolvedNameImported() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-6955
  @Test
  public void testUnusedUnresolvedNameImportedSeveralTimes() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-6955
  @Test
  public void testUsedUnresolvedNameImportedSeveralTimes() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-13418
  @Test
  public void testOneUnsedOneMarked() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-13140
  @Test
  public void testPrivateModuleNames() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-9342, PY-13791
  @Test
  public void testMethodSpecialAttributes() {
    inspectionFixture.get().doTest();
  }

  // PY-12738
  @Test
  public void testNamespacePackageNameDoesntMatchFileName() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-13259
  @Test
  public void testNestedNamespacePackageName() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-11956
  @Test
  public void testIgnoredUnresolvedReferenceInUnionType() {
    CodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();
    final String testName = inspectionFixture.get().getTestName(true);
    final String inspectionName = inspectionFixture.get().getInspectionClass().getSimpleName();
    myFixture.configureByFile("inspections/" + inspectionName + "/" + testName + ".py");
    myFixture.enableInspections(inspectionFixture.get().getInspectionClass());
    final String attrQualifiedName = "inspections." + inspectionName + "." + testName + ".A.foo";
    String quickFixName = PyBundle.message("QFIX.ignore.unresolved.reference.0", attrQualifiedName);
    final IntentionAction intentionAction = myFixture.findSingleIntention(quickFixName);
    assertNotNull(intentionAction);
    myFixture.launchAction(intentionAction);
    myFixture.checkHighlighting(true, false, true);
  }

  protected VirtualFile prepareFile() {
    CodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();
    myFixture.copyDirectoryToProject(inspectionFixture.get().getTestDirectoryPath(), "");
    return myFixture.configureByFile(inspectionFixture.get().getTestDirectoryPath() + "/" + inspectionFixture.get().getTestName(true) + ".py").getVirtualFile();
  }

  protected void doEvaluateExpressionTest(@NotNull VirtualFile mainFile, @NotNull String expression, int lineNumber) {
    CodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();
    PsiElement element = ReadAction.computeBlocking(() -> PyDebugSupportUtils.getContextElement(myFixture.getProject(),
                                                                     XSourcePositionImpl.create(mainFile, lineNumber)));
    final PyExpressionCodeFragmentImpl fragment = new PyExpressionCodeFragmentImpl(myFixture.getProject(), "fragment.py", expression, true);
    fragment.setContext(element);
    myFixture.configureFromExistingVirtualFile(fragment.getVirtualFile());
    myFixture.enableInspections(inspectionFixture.get().getInspectionClass());
    myFixture.checkHighlighting(true, false, true);
  }

  @Test
  public void testEvaluateExpressionBuiltins() {
    VirtualFile mainFile = prepareFile();
    doEvaluateExpressionTest(mainFile, "len(a)", 2);
    doEvaluateExpressionTest(mainFile, "a", 2);
  }

  @Test
  public void testEvaluateExpressionInsideFunction() {
    VirtualFile mainFile = prepareFile();
    doEvaluateExpressionTest(mainFile, "a", 3);
    doEvaluateExpressionTest(mainFile, "s", 3);
  }

  // PY-14309
  @Test
  public void testEvaluateExpressionClass() {
    VirtualFile mainFile = prepareFile();
    doEvaluateExpressionTest(mainFile, "s", 4);
    doEvaluateExpressionTest(mainFile, "self", 4);
    doEvaluateExpressionTest(mainFile, "self.a", 4);
  }

  // PY-13554
  @Test
  public void testDocstringTypeFromSubModule() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-13969
  @Test
  public void testStubsOfNestedClasses() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-14359, PY-14158
  @Test
  public void testInspectionSettingsSerializable() {
    final PyUnresolvedReferencesInspection inspection = new PyUnresolvedReferencesInspection();
    inspection.ignoredIdentifiers.add("foo.Bar.*");
    final Element serialized = new Element("tmp");
    inspection.writeSettings(serialized);
    assertTrue(JDOMUtil.writeElement(serialized).contains("foo.Bar.*"));
  }

  @Test
  public void testMetaClassMembers() {
    ((CodeInsightTestFixtureImpl)inspectionFixture.get().getFixture()).canChangeDocumentDuringHighlighting(true);
    inspectionFixture.get().doTest();
  }

  // PY-14398
  @Test
  public void testImportToContainingFileInPackage() {
    inspectionFixture.get().doMultiFileTest("p1/__init__.py");
  }

  // PY-11401
  @Test
  public void testNoUnresolvedReferencesForClassesWithBadMRO() {
    inspectionFixture.get().doTest();
  }

  // PY-11401
  @Test
  public void testFallbackToOldStyleMROIfUnresolvedAncestorsAndC3Fails() {
    inspectionFixture.get().doTest();
  }

  // PY-11401
  @Test
  public void testOverriddenMRO() {
    inspectionFixture.get().doTest();
  }

  // PY-11401
  @Test
  public void testOverriddenMROInAncestors() {
    inspectionFixture.get().doTest();
  }

  // PY-15002
  @Test
  public void testIncorrectFileLevelMetaclass() {
    inspectionFixture.get().doTest();
  }

  // PY-11541
  @Test
  public void testBaseStringCheck() {
    inspectionFixture.get().doTest();
  }

  // PY-16146
  @Test
  public void testUnresolvedSubscriptionOnClass() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testBuiltinListGetItem() {
    inspectionFixture.get().doTest();
  }

  // PY-13395
  @Test
  public void testPropertyNotListedInSlots() {
    inspectionFixture.get().doTest();
  }

  // PY-18751
  @Test
  public void testStringWithFormatSyntax() {
    inspectionFixture.get().doTest();
  }

  // PY-18751
  @Test
  public void testStringWithPercentSyntax() {
    inspectionFixture.get().doTest();
  }

  // PY-18254
  @Test
  public void testVarargsAnnotatedWithFunctionComment() {
    inspectionFixture.get().doTest();
  }

  // PY-13734
  @Test
  public void testDunderClass() {
    inspectionFixture.get().doTest();
  }

  // PY-21224
  @Test
  public void testSixWithMetaclass() {
    inspectionFixture.get().enablePyiStubsForPackages("six");
    inspectionFixture.get().doTest();
  }

  // PY-21651
  @Test
  public void testInstanceAttributeCreatedThroughWithStatement() {
    inspectionFixture.get().doTest();
  }

  // PY-21651
  @Test
  public void testInstanceAttributeCreatedThroughWithStatementInAnotherFile() {
    CodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();
    inspectionFixture.get().doMultiFileTest();

    final VirtualFile fooVFile = myFixture.getFile().getVirtualFile().getParent().getChildren()[1];
    assertEquals("foo.py", fooVFile.getName());

    final PsiFile fooPsiFile = ReadAction.computeBlocking(() -> PsiManager.getInstance(myFixture.getProject()).findFile(fooVFile));
    assertNotParsed(fooPsiFile);
  }

  // PY-23164
  @Test
  public void testInstanceAttributeCreatedInsideWithStatement() {
    inspectionFixture.get().doTest();
  }

  // PY-22828
  @Test
  public void testNoProtectedBuiltinNames() {
    inspectionFixture.get().doTest();
  }

  // PY-22741, PY-22808
  @Test
  public void testListIndexedByUnknownType() {
    inspectionFixture.get().doTest();
  }

  // PY-23540
  @Test
  public void testMemberFromMetaclassWhenSuperclassMetaclassIsABCMeta() {
    inspectionFixture.get().runWithLanguageLevel(LanguageLevel.PYTHON34, () -> inspectionFixture.get().doTest());
  }

  // PY-23623
  @Test
  public void testCachedOperatorInRecursivelyTypeInference() {
    inspectionFixture.get().doTest();
  }

  // PY-25118
  @Test
  public void testInnerClassAsNamedTupleDefinitionMember() {
    inspectionFixture.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> inspectionFixture.get().doTest());
  }

  // PY-5500
  @Test
  public void testUnknownElementInDunderAll() {
    inspectionFixture.get().doTest();
  }

  // PY-15071
  @Test
  public void testImportedPrivateNameListedInDunderAll() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-25695
  @Test
  public void testDynamicDunderAll() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-25794
  @Test
  public void testStubOnlyReExportedModule() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-24637
  @Test
  public void testPy2TrueInDocTest() {
    inspectionFixture.get().doTest();
  }

  // PY-20889
  @Test
  public void testTypeAssertionInBooleanOperations() {
    inspectionFixture.get().doTest();
  }

  // PY-22312
  @Test
  public void testUnionContainingUnknownType() {
    inspectionFixture.get().doTest();
  }

  // PY-26368
  @Test
  public void testForwardReferencesInClassBody() {
    inspectionFixture.get().doTest();
  }

  // PY-7251
  @Test
  public void testImportHighlightLevel() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-26243
  @Test
  public void testNotImportedModuleInDunderAll() {
    inspectionFixture.get().doMultiFileTest("pkg/__init__.py");
  }

  // PY-26243
  @Test
  public void testNotImportedPackageInDunderAll() {
    inspectionFixture.get().doMultiFileTest("pkg/__init__.py");
  }

  // PY-27146
  @Test
  public void testPrivateMemberOwnerResolvedToStub() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-28017
  @Test
  public void testModuleWithGetAttr() {
    inspectionFixture.get().runWithLanguageLevel(LanguageLevel.PYTHON37, () -> inspectionFixture.get().doMultiFileTest());
  }

  // PY-22868
  @Test
  public void testStubWithGetAttr() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-27913
  @Test
  public void testDunderClassGetItem() {
    inspectionFixture.get().runWithLanguageLevel(LanguageLevel.PYTHON37, () -> inspectionFixture.get().doTest());
  }


  // PY-28332
  @Test
  public void testIndirectFromImport() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-18629
  @Test
  public void testPreferImportedModuleOverNamespacePackage() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-22221
  @Test
  public void testFunctionInIgnoredIdentifiers() {
    CodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();
    myFixture.copyDirectoryToProject(inspectionFixture.get().getTestDirectoryPath(), "");
    final PsiFile currentFile = myFixture.configureFromTempProjectFile("a.py");

    final PyUnresolvedReferencesInspection inspection = new PyUnresolvedReferencesInspection();
    inspection.ignoredIdentifiers.add("mock.patch.*");

    myFixture.enableInspections(inspection);
    myFixture.checkHighlighting(true, false, true);

    inspectionFixture.get().assertProjectFilesNotParsed(currentFile);
    inspectionFixture.get().assertSdkRootsNotParsed(currentFile);
  }

  // PY-23632
  @Test
  public void testMockPatchObject() {
    inspectionFixture.get().enablePyiStubsForPackages("mock");
    final PsiFile file = inspectionFixture.get().getFixture().configureByFile(inspectionFixture.get().getTestDirectoryPath() + "/a.py");
    inspectionFixture.get().configureInspection();
    inspectionFixture.get().assertSdkRootsNotParsed(file);
  }

  // PY-20197
  @Test
  public void testClassLevelImportUsedInsideMethod() {
    inspectionFixture.get().doTestByText("""
                   class DateParser:
                       from datetime import datetime
                       def __init__(self):
                           self.value = self.datetime(2016, 1, 1)""");
  }

  // PY-19599
  @Test
  public void testDefinedInParameterDefaultAndBody() {
    inspectionFixture.get().doTestByText("""
                   def f(p=(x for x in [])):
                       x = 1
                       return x""");
  }

  // PY-20530
  @Test
  public void testSelfInAnnotationAndTypeComment() {
    inspectionFixture.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> inspectionFixture.get().doTestByText("""
                           class A:
                               def f1(self) -> <error descr="Unresolved reference 'self'">self</error>.B:
                                   pass

                               def f2(self):
                                   # type: () -> <warning descr="Unresolved reference 'self'">self</warning>.B
                                   pass

                               def f3(self):
                                   v3: self.B
                                   v4 = None  # type: self.B

                               v1: <error descr="Unresolved reference 'self'">self</error>.B
                               v2 = None  # type: <warning descr="Unresolved reference 'self'">self</warning>.B

                               class B:
                                   pass""")
    );
  }

  // PY-30383
  @Test
  public void testLambdaMember() {
    inspectionFixture.get().doTestByText("""
                   class SomeClass:
                       def __init__(self):
                           self.one = lambda x: True
                          \s
                       def some_method(self):
                           self.one.<warning descr="Cannot find reference 'abc' in '(x: Unknown) -> bool'">abc</warning>""");
  }

  @Test
  public void testNamedTupleFunction() {
    inspectionFixture.get().doTest();
  }

  // PY-22508
  @Test
  public void testFakesFromTypeshed() {
    inspectionFixture.get().doTestByText("print(<error descr=\"Unresolved reference 'function'\">function</error>)\n" +
                 "print(<error descr=\"Unresolved reference 'module'\">module</error>)");
  }

  // PY-29929
  @Test
  public void testAttrsSpecialAttribute() {
    inspectionFixture.get().runWithAdditionalClassEntryInSdkRoots(
      "packages",
      () -> inspectionFixture.get().doTestByText(
        """
          import attr

          @attr.s
          class C:
              a = attr.ib()

          print(C.__attrs_attrs__)
          print(C(1).__attrs_attrs__)"""
      )
    );
  }

  // PY-32927
  @Test
  public void testPrefixExpressionOnClassHavingSkeletons() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-35531
  @Test
  public void testAttributeDefinedInOverloadedDunderInit() {
    inspectionFixture.get().runWithLanguageLevel(
      LanguageLevel.PYTHON35,
      () -> inspectionFixture.get().doTestByText("""
                           from typing import overload
                           class Example:
                               @overload
                               def __init__(self, **kwargs): ...
                               def __init__(self, *args, **kwargs):
                                   self.__data = None
                               def test(self):
                                   return self.__data""")
    );
  }

  // PY-36008
  @Test
  public void testTypedDict() {
    inspectionFixture.get().runWithLanguageLevel(
      LanguageLevel.PYTHON38,
      () -> inspectionFixture.get().doTestByText("""
                           from typing import TypedDict
                           class X(TypedDict):
                               x: str
                           x = X(x='str')
                           x.clear()
                           x['x'] = 'rts'
                           x.<warning descr="Unresolved attribute reference 'clea' for class 'X'">clea</warning>()
                           x.<warning descr="Unresolved attribute reference 'x' for class 'X'">x</warning>()
                           x1: X = {'x1': 'str'}
                           x1['x1'] = 'rts'
                           x1.clear()
                           x1.<warning descr="Unresolved attribute reference 'clea' for class 'X'">clea</warning>()
                           x1.<warning descr="Unresolved attribute reference 'x' for class 'X'">x</warning>()""")
    );
  }

  // PY-31517
  @Test
  public void testNameDefinedAndUsedInsideDocstring() {
    inspectionFixture.get().doTestByText("""
                   ""\"
                   >>> def foo(bar):
                   ...     print(bar)

                   >>> foo("Hello")
                   Hello
                   ""\"""");
  }

  @TestFor(issues = "PY-89997")
  @Test
  public void testUnresolvedReferenceInDoctestBlock() {
    inspectionFixture.get().doTestByText("""
                   def foo():
                       ""\"
                       >>> <warning descr="Unresolved reference 'unresolved_name'">unresolved_name</warning>
                       ""\"""
                       pass
                   """);
  }

  @TestFor(issues = "PY-89997")
  @Test
  public void testNoUnresolvedReferenceInCodeBlock() {
    inspectionFixture.get().doTestByText("""
                   def foo():
                       ""\"
                       .. code-block:: python

                           unresolved_name
                       ""\"""
                       pass
                   """);
  }

  @TestFor(issues = "PY-89997")
  @Test
  public void testNoUnresolvedReferenceInCodeBlockWithDoctestPrompt() {
    inspectionFixture.get().doTestByText("""
                   def foo():
                       ""\"
                       .. code-block:: python

                           >>> unresolved_name
                       ""\"
                       pass
                   """);
  }

  @TestFor(issues = "PY-89997")
  @Test
  public void testUnresolvedReferenceInDoctestOutsideCodeBlock() {
    inspectionFixture.get().doTestByText("""
                   def foo():
                       ""\"
                       >>> <warning descr="Unresolved reference 'unresolved_name'">unresolved_name</warning>

                       .. code-block:: python

                           some_other_unresolved_name
                       ""\"
                       pass
                   """);
  }

  @TestFor(issues = "PY-89997")
  @Test
  public void testCodeBlockBeforeDoctest() {
    inspectionFixture.get().doTestByText("""
                   def foo():
                       ""\"
                       .. code-block:: python

                           some_unresolved_name

                       >>> <warning descr="Unresolved reference 'unresolved_name'">unresolved_name</warning>
                       ""\"
                       pass
                   """);
  }

  @TestFor(issues = "PY-89997")
  @Test
  public void testCodeBlockWithPromptBeforeDoctest() {
    inspectionFixture.get().doTestByText("""
                   def foo():
                       ""\"
                       .. code-block:: python

                           some_unresolved_name

                       >>> <warning descr="Unresolved reference 'unresolved_name'">unresolved_name</warning>
                       ... <warning descr="Unresolved reference 'more_unresolved'">more_unresolved</warning>
                       ""\"
                       pass
                   """);
  }

  @TestFor(issues = "PY-89997")
  @Test
  public void testMultipleCodeBlocksNoInspections() {
    inspectionFixture.get().doTestByText("""
                   def foo():
                       ""\"
                       .. code-block:: python

                           first_unresolved_name

                       .. code-block:: python

                           second_unresolved_name
                       ""\"
                       pass
                   """);
  }

  @TestFor(issues = "PY-89997")
  @Test
  public void testDoctestBetweenCodeBlocks() {
    inspectionFixture.get().doTestByText("""
                   def foo():
                       ""\"
                       .. code-block:: python

                           first_code_block_unresolved

                       >>> <warning descr="Unresolved reference 'unresolved_name'">unresolved_name</warning>
                       ... <warning descr="Unresolved reference 'more_unresolved'">more_unresolved</warning>

                       .. code-block:: python

                           second_code_block_unresolved
                       ""\"
                       pass
                   """);
  }

  @TestFor(issues = "PY-27635")
  @Test
  public void testUnresolvedSphinxRoleReference() {
    inspectionFixture.get().doTestByText("""
                   def foo():
                       ""\":py:func:`<warning descr="Unresolved reference 'missing_func'">missing_func</warning>`""\"
                       pass
                   """);
  }

  @TestFor(issues = "PY-27635")
  @Test
  public void testResolvedSphinxRoleReferenceHasNoWarning() {
    inspectionFixture.get().doTestByText("""
                   class MyClass:
                       def my_method(self):
                           pass

                   def foo():
                       ""\"See :py:class:`MyClass` and :py:meth:`MyClass.my_method`.""\"
                       pass
                   """);
  }

  // Sphinx resolves a dotted target through its own inventory, which can hold an object this project does not see.
  @TestFor(issues = "PY-27635")
  @Test
  public void testSphinxRoleWithUnresolvedHeadIsNotWarned() {
    inspectionFixture.get().doTestByText("""
                   def foo():
                       ""\"See :py:class:`pandas.DataFrame` and :py:func:`numpy.zeros`.""\"
                       pass
                   """);
  }

  @TestFor(issues = "PY-27635")
  @Test
  public void testSphinxRoleWithResolvedHeadIsWarned() {
    inspectionFixture.get().doTestByText("""
                   class MyClass:
                       pass

                   def foo():
                       ""\":py:meth:`MyClass.<warning descr="Unresolved reference 'missing'">missing</warning>`""\"
                       pass
                   """);
  }

  @TestFor(issues = "PY-27635")
  @Test
  public void testSphinxDirectiveReferenceIsNotWarned() {
    inspectionFixture.get().doTestByText("""
                   def foo():
                       ""\".. py:class:: UndocumentedElsewhere""\"
                       pass
                   """);
  }

  // PY-37755 PY-2700
  @Test
  public void testGlobalResolveAttribute() {
    inspectionFixture.get().doTest();
  }

  // PY-39078
  @Test
  public void testNoneAttribute() {
    inspectionFixture.get().doTestByText("a = None\n" +
                 "a.<warning descr=\"Unresolved attribute reference 'append' for class 'None'\">append</warning>(10)");
  }

  // PY-30190
  @Test
  public void testUnresolvedReferenceInDecoratedClass() {
    inspectionFixture.get().runWithLanguageLevel(
      LanguageLevel.getLatest(),
      () -> inspectionFixture.get().doTestByText("""
                           def foo(cls):
                               return cls
                           
                           
                           @foo
                           class Bar2(object):
                               def __init__(self):
                                   print(self.<warning descr="Unresolved attribute reference 'hello' for class 'Bar2'">hello</warning>)
                           """)
    );
  }

  // PY-39682
  @Test
  public void testWildcardIgnorePatternReferenceForNestedBinaryModule() {
    CodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();
    inspectionFixture.get().runWithAdditionalClassEntryInSdkRoots(inspectionFixture.get().getTestDirectoryPath() + "/site-packages", () -> {
      inspectionFixture.get().runWithAdditionalClassEntryInSdkRoots(inspectionFixture.get().getTestDirectoryPath() + "/python_stubs", () -> {
        myFixture.configureByFile(inspectionFixture.get().getTestDirectoryPath() + "/a.py");
        final PyUnresolvedReferencesInspection inspection = new PyUnresolvedReferencesInspection();
        inspection.ignoredIdentifiers.add("pkg.*");
        myFixture.enableInspections(inspection);
        myFixture.checkHighlighting(true, false, true);
        inspectionFixture.get().assertSdkRootsNotParsed(myFixture.getFile());
        inspectionFixture.get().assertProjectFilesNotParsed(myFixture.getFile());
      });
    });
  }

  // PY-44918
  @Test
  public void testResolvePathImportToUserFile() {
    inspectionFixture.get().doMultiFileTest("resolvePathImportToUserFile.py");
  }

  // PY-48166
  @Test
  public void testDisabledNumpyPyiStubs() {
    Registry.get("enable.numpy.pyi.stubs").setValue(false, inspectionFixture.get().getTestRootDisposable());
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-48166
  @Test
  public void testEnabledNumpyPyiStubs() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-48012
  @Test
  public void testUnresolvedKeywordPattern() {
    inspectionFixture.get().runWithLanguageLevel(LanguageLevel.PYTHON310, () -> inspectionFixture.get().doTest());
  }

  // PY-63361
  @Test
  public void testParametrizationOfClassWithTypeParameterListIsNotReported() {
    inspectionFixture.get().runWithLanguageLevel(LanguageLevel.PYTHON312, () -> {
      inspectionFixture.get().doTestByText("""
                   class MyGeneric[T]:
                       pass
                   
                   class Sub(MyGeneric[int]):
                       pass
                   """);
    });
  }

  // PY-76895
  @Test
  public void testForwardReferenceInTypeParameterBound() {
    inspectionFixture.get().runWithLanguageLevel(LanguageLevel.PYTHON312, () -> {
      inspectionFixture.get().doTestByText("""
                   class ClassA[S: ForwardReference[int], T: "ForwardReference[str]"]:  # OK
                       ...
                   class ClassB[T: (ForwardReference[int], "ForwardReference[str]", bytes)]:  # OK
                       ...
                   class ClassC[T = ForwardReference[int], T1 = "ForwardReference[str]"]:  # OK
                       ...
                   class ForwardReference[T]: ...
                   """);
    });
  }

  // PY-74257 simple example, depth two, no packages (__init__.py files)
  @Test
  public void testImportFromNestedDirectory1() {
    inspectionFixture.get().runWithLanguageLevel(LanguageLevel.getLatest(), () -> {
      inspectionFixture.get().doMultiFileTest("Main.py");
    });
  }

  // PY-74257 depth three with packages, but implicit package 'project', i.e., no __init__.py in directory 'project'
  @Test
  public void testImportFromNestedDirectory2() {
    inspectionFixture.get().runWithLanguageLevel(LanguageLevel.getLatest(), () -> {
      inspectionFixture.get().doMultiFileTest("Main.py");
    });
  }

  // PY-74257 depth three with packages, like before but with an explicit package 'project'
  @Test
  public void testImportFromNestedDirectory3() {
    inspectionFixture.get().runWithLanguageLevel(LanguageLevel.getLatest(), () -> {
      inspectionFixture.get().doMultiFileTest("Main.py");
    });
  }

  // PY-78413
  @Test
  public void testAsyncAwaitWarningOnImportedFun() {
    inspectionFixture.get().runWithLanguageLevel(LanguageLevel.getLatest(), () -> {
      inspectionFixture.get().doMultiFileTest();
    });
  }

  // PY-78413
  @Test
  public void testAsyncAwaitWarningOnImportedFunReturnAwaitable() {
    inspectionFixture.get().runWithLanguageLevel(LanguageLevel.getLatest(), () -> {
      inspectionFixture.get().doMultiFileTest();
    });
  }

  // PY-78413
  @Test
  public void testAsyncAwaitWarningOnImportedFunOverloaded() {
    inspectionFixture.get().runWithLanguageLevel(LanguageLevel.getLatest(), () -> {
      inspectionFixture.get().doMultiFileTest();
    });
  }
}