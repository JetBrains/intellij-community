// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.codeInspection.InspectionProfileEntry;
import com.intellij.codeInspection.LocalInspectionTool;
import com.intellij.codeInspection.ex.LocalInspectionToolWrapper;
import com.intellij.idea.TestFor;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.documentation.docstrings.DocStringFormat;
import com.jetbrains.python.fixtures.PyProjectStructureTestUtilKt;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.inspections.PyArgumentEqualDefaultInspection;
import com.jetbrains.python.inspections.PyBroadExceptionInspection;
import com.jetbrains.python.inspections.PyByteLiteralInspection;
import com.jetbrains.python.inspections.PyChainedComparisonsInspection;
import com.jetbrains.python.inspections.PyClassicStyleClassInspection;
import com.jetbrains.python.inspections.PyComparisonWithNoneInspection;
import com.jetbrains.python.inspections.PyDecoratorInspection;
import com.jetbrains.python.inspections.PyDefaultArgumentInspection;
import com.jetbrains.python.inspections.PyDictCreationInspection;
import com.jetbrains.python.inspections.PyDictDuplicateKeysInspection;
import com.jetbrains.python.inspections.PyExceptClausesOrderInspection;
import com.jetbrains.python.inspections.PyExceptionInheritInspection;
import com.jetbrains.python.inspections.PyFromFutureImportInspection;
import com.jetbrains.python.inspections.PyInconsistentIndentationInspection;
import com.jetbrains.python.inspections.PyIncorrectDocstringInspection;
import com.jetbrains.python.inspections.PyInitNewSignatureInspection;
import com.jetbrains.python.inspections.PyInspection;
import com.jetbrains.python.inspections.PyListCreationInspection;
import com.jetbrains.python.inspections.PyMandatoryEncodingInspection;
import com.jetbrains.python.inspections.PyMethodFirstArgAssignmentInspection;
import com.jetbrains.python.inspections.PyMethodParametersInspection;
import com.jetbrains.python.inspections.PyMissingOrEmptyDocstringInspection;
import com.jetbrains.python.inspections.PyNestedDecoratorsInspection;
import com.jetbrains.python.inspections.PyNonAsciiCharInspection;
import com.jetbrains.python.inspections.PyPropertyDefinitionInspection;
import com.jetbrains.python.inspections.PyReturnFromInitInspection;
import com.jetbrains.python.inspections.PySetFunctionToLiteralInspection;
import com.jetbrains.python.inspections.PyShadowingBuiltinsInspection;
import com.jetbrains.python.inspections.PyShadowingNamesInspection;
import com.jetbrains.python.inspections.PySimplifyBooleanCheckInspection;
import com.jetbrains.python.inspections.PySingleQuotedDocstringInspection;
import com.jetbrains.python.inspections.PySuperArgumentsInspection;
import com.jetbrains.python.inspections.PyTrailingSemicolonInspection;
import com.jetbrains.python.inspections.PyTupleItemAssignmentInspection;
import com.jetbrains.python.inspections.PyUnnecessaryBackslashInspection;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.impl.PyBuiltinCache;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixture.fixme;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Inspections
@Layers.Functional
public class PythonInspectionsTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture, LanguageLevel.PYTHON27);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testReturnValueFromInit() {
    LocalInspectionTool inspection = new PyReturnFromInitInspection();
    doTest(py.get().getTestName(true), inspection);
  }

  private void doTest(String testName, LocalInspectionTool localInspectionTool) {
    EdtTestUtil.runInEdtAndWait(() -> py.get().getFixture().testInspection("inspections/" + testName, new LocalInspectionToolWrapper(localInspectionTool)));
  }

  private void doTestWithPy3k(String testName, LocalInspectionTool localInspectionTool) {
    doTestWithLanguageLevel(testName, localInspectionTool, LanguageLevel.PYTHON34);
  }

  private void doTestWithLanguageLevel(String testName,
                                       LocalInspectionTool localInspectionTool,
                                       LanguageLevel languageLevel) {
    py.get().runWithLanguageLevel(languageLevel, () -> doTest(testName, localInspectionTool));
  }

  @Test
  public void testPyMethodFirstArgAssignmentInspection() {
    LocalInspectionTool inspection = new PyMethodFirstArgAssignmentInspection();
    doTest(py.get().getTestName(false), inspection);
  }

  @Test
  public void testPyMethodParametersInspection() {
    doHighlightingTest(PyMethodParametersInspection.class);
  }

  @Test
  public void testPyMethodParametersInspectionInitSubclass() {
    doHighlightingTest(PyMethodParametersInspection.class, LanguageLevel.PYTHON36);
  }

  @Test
  public void testPyMethodParametersInspectionClassGetItem() {
    doHighlightingTest(PyMethodParametersInspection.class, LanguageLevel.PYTHON37);
  }

  // PY-14896
  @Test
  public void testPyMethodParametersInspectionAbstractClassAndStaticMethods() {
    doHighlightingTest(PyMethodParametersInspection.class, LanguageLevel.PYTHON34);
  }

  @Test
  public void testPyNestedDecoratorsInspection() {
    LocalInspectionTool inspection = new PyNestedDecoratorsInspection();
    doTest(py.get().getTestName(false), inspection);
  }

  @Test
  public void testPyTrailingSemicolonInspection() {
    LocalInspectionTool inspection = new PyTrailingSemicolonInspection();
    doTest(py.get().getTestName(false), inspection);
  }

  @Test
  public void testPyDictCreationInspection() {
    doHighlightingTest(PyDictCreationInspection.class, LanguageLevel.PYTHON26);
  }

  @Test
  public void testPyClassicStyleClassInspection() {
    doHighlightingTest(PyClassicStyleClassInspection.class);
  }

  @Test
  public void testPyExceptClausesOrderInspection() {
    doHighlightingTest(PyExceptClausesOrderInspection.class, LanguageLevel.PYTHON26);
  }

  @Test
  public void testPyExceptionInheritInspection() {
    doHighlightingTest(PyExceptionInheritInspection.class);
  }

  @Test
  public void testPyDefaultArgumentInspection() {
    doHighlightingTest(PyDefaultArgumentInspection.class);
  }

  @Test
  public void testPyDocstringInspection() {
    LocalInspectionTool inspection = new PyMissingOrEmptyDocstringInspection();
    doTest(py.get().getTestName(false), inspection);
  }

  //PY-3373
  @Test
  public void testPyDocstringParametersInspection() {
    py.get().runWithDocStringFormat(DocStringFormat.REST, () -> doHighlightingTest(PyIncorrectDocstringInspection.class, LanguageLevel.PYTHON34));
  }

  // PY-9795
  @Test
  public void testGoogleDocstringParametersInspection() {
    py.get().runWithDocStringFormat(DocStringFormat.GOOGLE, () -> doHighlightingTest(PyIncorrectDocstringInspection.class, LanguageLevel.PYTHON34));
  }

  @TestFor(issues = "PY-92707")
  @Test
  public void testDocstringTypeContradictingAnnotationIsReported() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    py.get().runWithDocStringFormat(DocStringFormat.REST, () -> {
      myFixture.configureByText(PythonFileType.INSTANCE, """
        def f(x: str):
            \"""
            :param x: a value
            :type x: <weak_warning>int</weak_warning>
            \"""


        def g(x: int):
            \"""
            :param x: a value
            :type x: int
            \"""
        """);
      myFixture.enableInspections(PyIncorrectDocstringInspection.class);
      fixme("PY-92707", AssertionError.class, "missing (4:14/3 at offset 58): 'int' (*)",
            () -> myFixture.checkHighlighting(true, false, true));
    });
  }

  @Test
  public void testPySimplifyBooleanCheckInspection() {
    doHighlightingTest(PySimplifyBooleanCheckInspection.class, LanguageLevel.PYTHON26);
  }

  @Test
  public void testPySimplifyBooleanCheckInspectionAnnotations() {
    doHighlightingTest(PySimplifyBooleanCheckInspection.class, LanguageLevel.PYTHON313);
  }

  @Test
  public void testPyFromFutureImportInspection() {
    doHighlightingTest(PyFromFutureImportInspection.class, LanguageLevel.PYTHON26);
  }

  @Test
  public void testPyFromFutureImportInspectionDocString() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("inspections/PyFromFutureImportInspection/module_docstring.py");
    myFixture.enableInspections(PyFromFutureImportInspection.class);
    myFixture.checkHighlighting(true, false, false);
  }

  @Test
  public void testPyComparisonWithNoneInspection() {
    LocalInspectionTool inspection = new PyComparisonWithNoneInspection();
    doTest(py.get().getTestName(false), inspection);
  }

  @Test
  public void testPySuperArgumentsInspection() {
    LocalInspectionTool inspection = new PySuperArgumentsInspection();
    doTest(py.get().getTestName(false), inspection);
  }

  @Test
  public void testPyByteLiteralInspection() {
    doHighlightingTest(PyByteLiteralInspection.class);
  }

  @Test
  public void testPyTupleItemAssignmentInspection() {
    LocalInspectionTool inspection = new PyTupleItemAssignmentInspection();
    doTest(py.get().getTestName(false), inspection);
  }

  private void doHighlightingTest(final Class<? extends PyInspection> inspectionClass) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("inspections/" + py.get().getTestName(false) + "/test.py");
    myFixture.enableInspections(inspectionClass);
    myFixture.checkHighlighting(true, false, true);
  }

  private void doHighlightingTest(final Class<? extends PyInspection> inspectionClass, final LanguageLevel languageLevel) {
    py.get().runWithLanguageLevel(languageLevel, () -> doHighlightingTest(inspectionClass));
  }

  private void doHighlightingTest(InspectionProfileEntry entry, final LanguageLevel languageLevel) {
    py.get().runWithLanguageLevel(languageLevel, () -> doHighlightingTest(entry));
  }

  private void doHighlightingTest(InspectionProfileEntry entry) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("inspections/" + py.get().getTestName(false) + "/test.py");
    myFixture.enableInspections(entry);
    myFixture.checkHighlighting(true, false, true);
  }

  @Test
  public void testPyPropertyDefinitionInspection26() {
    doHighlightingTest(PyPropertyDefinitionInspection.class, LanguageLevel.PYTHON26);
  }

  // PY-11426
  @Test
  public void testPyPropertyDefinitionInspection33() {
    doHighlightingTest(PyPropertyDefinitionInspection.class, LanguageLevel.PYTHON34);
  }

  // PY-40180
  @Test
  public void testEmptyProtocolProperty() {
    doHighlightingTest(PyPropertyDefinitionInspection.class, LanguageLevel.getLatest());
  }

  @Test
  public void testInconsistentIndentation() {
    doHighlightingTest(PyInconsistentIndentationInspection.class, LanguageLevel.PYTHON26);
  }

  @Test
  public void testPyChainedComparisonsInspection() {
    doHighlightingTest(PyChainedComparisonsInspection.class);
  }

  @Test
  public void testPyChainedComparisonsInspectionWithConstantInTheMiddle() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("inspections/" + py.get().getTestName(false) + "/test.py");
    PyChainedComparisonsInspection inspection = new PyChainedComparisonsInspection();
    myFixture.enableInspections(inspection);
    inspection.ignoreConstantInTheMiddle = true;
    myFixture.checkHighlighting(true, false, true);
  }

  @Test
  public void testPyBroadExceptionInspection() {
    doHighlightingTest(PyBroadExceptionInspection.class);
  }

  @Test
  public void testPyDictDuplicateKeysInspection() {
    doHighlightingTest(PyDictDuplicateKeysInspection.class, LanguageLevel.PYTHON37);
  }

  @Test
  public void testPyListCreationInspection() {         //PY-2823
    doHighlightingTest(PyListCreationInspection.class);
  }

  @Test
  public void testPyUnnecessaryBackslashInspection() {    //PY-2952
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> doHighlightingTest(PyUnnecessaryBackslashInspection.class));
  }

  @Test
  public void testPySingleQuotedDocstringInspection() {    //PY-1445
    doHighlightingTest(PySingleQuotedDocstringInspection.class);
  }

  @Test
  public void testPyArgumentEqualDefaultInspection() {    //PY-3125
    final LanguageLevel languageLevel = PyProjectStructureTestUtilKt.findLanguageLevelForTests(py.get().getFixture().getModule());

    py.get().runWithAdditionalFileInLibDir(
      PyBuiltinCache.getBuiltinsFileName(languageLevel),
      """
        class property(object):
          def __init__(self, fget=None, fset=None, fdel=None, doc=None):
            pass
        def open(file, mode='r', buffering=None, encoding=None, errors=None, newline=None, closefd=True):
          pass""",
      (_) -> doHighlightingTest(PyArgumentEqualDefaultInspection.class)
    );
  }

  @Test
  public void testPyArgumentEqualDefaultInspectionPy3() {
    doHighlightingTest(PyArgumentEqualDefaultInspection.class, LanguageLevel.PYTHON34);
  }

  @Test
  public void testPyNonAsciiCharInspection() {    //PY-5868
    doHighlightingTest(PyNonAsciiCharInspection.class);
  }

  @Test
  public void testPyNonAsciiCharReferenceInspection() {
    doHighlightingTest(PyNonAsciiCharInspection.class);
  }

  @Test
  public void testPySetFunctionToLiteralInspection() {    //PY-3120
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> doHighlightingTest(PySetFunctionToLiteralInspection.class));
  }

  @Test
  public void testPyDecoratorInspection() {    //PY-3348
    doHighlightingTest(PyDecoratorInspection.class);
  }

  // PY-5807
  @Test
  public void testPyShadowingBuiltinsInspection() {
    doHighlightingTest(PyShadowingBuiltinsInspection.class);
  }

  @Test
  public void testPyShadowingNamesInspection() {
    doHighlightingTest(PyShadowingNamesInspection.class);
  }

  // PY-21645
  @Test
  public void testInspectionsDisabledInFunctionTypeComments() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyIncorrectDocstringInspection.class);
    myFixture.enableInspections(PyMissingOrEmptyDocstringInspection.class);
    myFixture.enableInspections(PySingleQuotedDocstringInspection.class);
    myFixture.enableInspections(PyByteLiteralInspection.class);
    myFixture.enableInspections(PyMandatoryEncodingInspection.class);
    myFixture.enableInspections(PyNonAsciiCharInspection.class);

    myFixture.configureByFile("inspections/" + py.get().getTestName(false) + "/test.py");
    myFixture.checkHighlighting(true, false, true);
  }

  // PY-32364
  @Test
  public void testAddEncodingInDisabledPy3() {
    final PyMandatoryEncodingInspection inspection = new PyMandatoryEncodingInspection();
    inspection.myAllPythons = false;
    doHighlightingTest(inspection, LanguageLevel.PYTHON34);
  }

  // PY-32364
  @Test
  public void testAddEncodingInEnabledPy3() {
    final PyMandatoryEncodingInspection inspection = new PyMandatoryEncodingInspection();
    inspection.myAllPythons = true;
    doHighlightingTest(inspection, LanguageLevel.PYTHON34);
  }
}
