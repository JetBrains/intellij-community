// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.refactoring;

import com.intellij.codeInsight.TargetElementUtil;
import com.intellij.idea.TestFor;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.refactoring.BaseRefactoringProcessor;
import com.intellij.refactoring.util.TextOccurrencesUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.IncorrectOperationException;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.documentation.docstrings.DocStringFormat;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyTargetExpression;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Refactoring
@Layers.Functional
public class PyRenameTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  public static final String RENAME_DATA_PATH = "refactoring/rename/";

  @Test
  public void testRenameField() {  // PY-457
    doTest("qu");
  }

  @Test
  public void testSearchInStrings() {  // PY-670
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile(RENAME_DATA_PATH + py.get().getTestName(true) + ".py");
    final PsiElement element = ReadAction.computeBlocking(() -> TargetElementUtil.findTargetElement(myFixture.getEditor(), TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED |
                                                                                          TargetElementUtil.ELEMENT_NAME_ACCEPTED));
    assertNotNull(element);
    EdtTestUtil.runInEdtAndWait(() -> myFixture.renameElement(element, "bar", true, false));
    myFixture.checkResultByFile(RENAME_DATA_PATH + py.get().getTestName(true) + "_after.py");
  }

  @Test
  public void testRenameParameter() {  // PY-385
    doTest("qu");
  }

  @Test
  public void testRenameParameterWithDecorator() { // PY-11858
    doTest("bar");
  }

  @Test
  public void testRenameMultipleDefinitionsLocal() {  // PY-727
    doTest("qu");
  }

  @Test
  public void testRenameInheritors() {
    doTest("qu");
  }

  @Test
  public void testRenameInitCall() {  // PY-1364
    doTest("Qu");
  }

  @Test
  public void testRenameInstanceVar() {  // PY-1472
    doTest("_x");
  }

  @Test
  public void testRenameLocalWithComprehension() {  // PY-1618
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> doTest("bar"));
  }

  @Test
  public void testRenameLocalWithComprehension2() {  // PY-1618
    doTest("bar");
  }

  @Test
  public void testRenameLocalWithGenerator() {  // PY-3030
    doTest("bar");
  }

  @Test
  public void testRenameLocalWithNestedGenerators() {  // PY-3030
    doTest("bar");
  }

  @Test
  public void testUpdateAll() {  // PY-986
    doTest("bar");
  }

  @Test
  public void testRestRenameParameter() {
    doTest("bar");
  }

  @Test
  public void testRestRenameType() {
    doTest("Shazam");
  }

  @Test
  public void testRenameGlobal() {
    doTest("bar");
  }

  @Test
  public void testRenameGlobalWithoutToplevel() { // PY-3547
    doTest("bar");
  }

  @Test
  public void testRenameSlots() {  // PY-4195
    doTest("bacon");
  }
  
  @Test
  public void testRenameKeywordArgument() {  // PY-3890
    doTest("baz");
  }
  
  @Test
  public void testRenameTarget() {  // PY-5146
    doTest("bar");
  }

  @Test
  public void testRenameAugAssigned() {  // PY-3698
    doTest("bar");
  }

  @Test
  public void testRenameReassignedParameter() {  // PY-3698
    doTest("bar");
  }

  @Test
  public void testRenameShadowingVariable() {  // PY-7342
    doTest("bar");
  }

  @Test
  public void testRenameProperty() {  // PY-5948
    doTest("bar");
  }

  @Test
  public void testClassNameConflict() {  // PY-2390
    doRenameConflictTest("Foo", "A class named 'Foo' is already defined in classNameConflict.py");
  }

  @Test
  public void testClassVsFunctionConflict() {
    doRenameConflictTest("Foo", "A function named 'Foo' is already defined in classVsFunctionConflict.py");
  }

  @Test
  public void testClassVsVariableConflict() {
    doRenameConflictTest("Foo", "A variable named 'Foo' is already defined in classVsVariableConflict.py");
  }

  @Test
  public void testNestedClassNameConflict() {
    doRenameConflictTest("Foo", "A class named 'Foo' is already defined in class 'C'");
  }

  @Test
  public void testFunctionNameConflict() {
    doRenameConflictTest("foo", "A function named 'foo' is already defined in functionNameConflict.py");
  }

  @Test
  public void testVariableNameConflict() {
    doRenameConflictTest("foo", "A variable named 'foo' is already defined in variableNameConflict.py");
  }

  // PY-8315
  @Test
  public void testRenamePropertyWithLambda() {
    doTest("bar");
  }

  // PY-8315
  @Test
  public void testRenameOldStyleProperty() {
    doTest("bar");
  }

  // PY-8857
  @Test
  public void testRenameImportSubModuleAs() {
    doMultiFileTest("bar.py");
  }

  // PY-8857
  @Test
  public void testRenameImportModuleAs() {
    doMultiFileTest("bar.py");
  }

  // PY-9047
  @Test
  public void testRenameSelfAndParameterAttribute() {
    doTest("bar");
  }

  // PY-4200
  @Test
  public void testRenameUpdatesImportReferences() {
    doMultiFileTest("baz.py");
  }

  @TestFor(issues="PY-53274")
  @Test
  public void testRenameModule() {
    doMultiFileTest("module.py", "__init__.py");
  }

  @TestFor(issues = "PY-91608")
  @Test
  public void testRenameModuleInLazyModules() {
    doMultiFileTest("renamed.py", "__init__.py");
  }

  @TestFor(issues = "PY-91608")
  @Test
  public void testRenameSubmoduleInLazyModules() {
    doMultiFileTest("renamed.py", "main.py");
  }

  @TestFor(issues = "PY-91608")
  @Test
  public void testRenamePackageInLazyModules() {
    doMultiFileTest("pkg2", "main.py");
  }

  // PY-3991
  @Test
  public void testRenamePackageUpdatesFirstFormImports() {
    doMultiFileTest("bar");
  }

  // PY-11879
  @Test
  public void testDocstringParams() {
    doTest("bar");
  }

  // PY-9795
  @Test
  public void testGoogleDocStringParam() {
    renameWithDocStringFormat(DocStringFormat.GOOGLE, "bar");
  }

  // PY-9795
  @Test
  public void testGoogleDocStringAttribute() {
    renameWithDocStringFormat(DocStringFormat.GOOGLE, "bar");
  }

  // PY-9795
  @Test
  public void testGoogleDocStringParamType() {
    renameWithDocStringFormat(DocStringFormat.GOOGLE, "Bar");
  }

  // PY-9795
  @Test
  public void testGoogleDocStringReturnType() {
    renameWithDocStringFormat(DocStringFormat.GOOGLE, "Bar");
  }

  // PY-16761
  @Test
  public void testGoogleDocStringPositionalVararg() {
    renameWithDocStringFormat(DocStringFormat.GOOGLE, "bar");
  }

  // PY-16761
  @Test
  public void testGoogleDocStringKeywordVararg() {
    renameWithDocStringFormat(DocStringFormat.GOOGLE, "bar");
  }

  // PY-16908
  @Test
  public void testNumpyDocStringCombinedParam() {
    renameWithDocStringFormat(DocStringFormat.NUMPY, "bar");
  }

  // PY-16760
  @Test
  public void testGoogleDocstringAttributeRenamesWithClassAttribute() {
    renameWithDocStringFormat(DocStringFormat.GOOGLE, "bar");
  }

  // PY-28549
  @Test
  public void testGoogleDocstringAttributeRenamesWithDataclassClassAttribute() {
    renameWithDocStringFormat(DocStringFormat.GOOGLE, "bar");
  }

  // PY-28549
  @Test
  public void testGoogleDocstringDataClassParameterRenamesWithClassAttribute() {
    renameWithDocStringFormat(DocStringFormat.GOOGLE, "bar");
  }

  // PY-28549
  @Test
  public void testGoogleDocstringDataClassParameterRenamesWithInitParameterOverClassAttribute() {
    renameWithDocStringFormat(DocStringFormat.GOOGLE, "bar");
  }

  // PY-2748
  @Test
  public void testFormatStringDictLiteral() {
    doUnsupportedOperationTest();
  }

  // PY-2748
  @Test
  public void testFormatStringNumericLiteralExpression() {
    doUnsupportedOperationTest();
  }
  
  // PY-19000
  @Test
  public void testStringAsPositionalFormatFunctionArgument() {
    doUnsupportedOperationTest();
  }
  
  // PY-19000
  @Test
  public void testSetAsPercentArg() {
    doUnsupportedOperationTest();
  }
  
  // PY-19000
  @Test
  public void testListAsPercentArg() {
    doUnsupportedOperationTest();
  }
  
  // PY-19000
  @Test
  public void testCallAsPercentArg() {
    doUnsupportedOperationTest();
  }
  
  // PY-19000
  @Test
  public void testStarAsFormatFunctionArg() {
    doUnsupportedOperationTest();
  }
  
  // PY-19000
  @Test
  public void testSubscriptionAsPercentArg() {
    doUnsupportedOperationTest();
  }
  
  // PY-19000
  @Test
  public void testBinaryAsPercentArg() {
    doUnsupportedOperationTest();
  }
  
  // PY-19000
  @Test
  public void testDictAsPercentArg() {
    doUnsupportedOperationTest();
  }

  // PY-22971
  @Test
  public void testTopLevelOverloadsAndImplementationRenameOverload() {
    doTest("bar");
  }

  // PY-22971
  @Test
  public void testTopLevelOverloadsAndImplementationRenameImplementation() {
    doTest("bar");
  }

  // PY-22971
  @Test
  public void testTopLevelOverloadsAndImplementationRenameCall() {
    doTest("bar");
  }

  // PY-22971
  @Test
  public void testOverloadsAndImplementationInClassRenameOverload() {
    doTest("bar");
  }

  // PY-22971
  @Test
  public void testOverloadsAndImplementationInClassRenameImplementation() {
    doTest("bar");
  }

  // PY-22971
  @Test
  public void testOverloadsAndImplementationInClassRenameCall() {
    doTest("bar");
  }

  // PY-22971
  @Test
  public void testOverloadsAndImplementationInImportedModuleRenameCall() {
    doMultiFileTest("bar");
  }

  // PY-22971
  @Test
  public void testOverloadsAndImplementationInImportedClassRenameCall() {
    doMultiFileTest("bar");
  }

  // PY-28199
  @Test
  public void testCamelCaseToSnakeCaseTransformation() {
    assertEquals("foo", PyNameSuggestionProvider.toUnderscores("foo"));
    assertEquals("foo", PyNameSuggestionProvider.toUnderscores("Foo"));
    assertEquals("foo", PyNameSuggestionProvider.toUnderscores("FOO"));
    assertEquals("foo_bar", PyNameSuggestionProvider.toUnderscores("FooBar"));
    assertEquals("foo_bar", PyNameSuggestionProvider.toUnderscores("foo_bar"));
    assertEquals("foo_bar", PyNameSuggestionProvider.toUnderscores("FOO_BAR"));
    assertEquals("__foo_bar", PyNameSuggestionProvider.toUnderscores("__Foo_Bar"));
    assertEquals("foo42bar", PyNameSuggestionProvider.toUnderscores("foo42bar"));
    assertEquals("foo42_bar", PyNameSuggestionProvider.toUnderscores("foo42Bar"));
    assertEquals("foo42_bar", PyNameSuggestionProvider.toUnderscores("FOO42BAR"));
    assertEquals("foo_bar", PyNameSuggestionProvider.toUnderscores("FOOBar"));
    assertEquals("foo_bar_baz", PyNameSuggestionProvider.toUnderscores("foo_BarBAZ"));
  }

  // PY-27749
  @Test
  public void testReferencesInsideFStringsNotReportedAsStringOccurrences() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile(RENAME_DATA_PATH + py.get().getTestName(true) + ".py");
    final PyTargetExpression attr = ReadAction.computeBlocking(() -> (PyTargetExpression)myFixture.getElementAtCaret());
    final GlobalSearchScope singleFileScope = GlobalSearchScope.fileScope(myFixture.getFile());
    final List<PsiElement> found = new ArrayList<>();
    ReadAction.runBlocking(() -> {
      TextOccurrencesUtil.processUsagesInStringsAndComments(attr, singleFileScope, attr.getName(), true, (psiElement, textRange) -> {
        found.add(psiElement);
        return true;
      });
    });
    assertThat(found).isEmpty();
  }

  // PY-21938
  @Test
  public void testRenameMethodDefinitionDeclaredInPyi() {
    doMultiFileTest("someOtherMethodRenamed");
  }

  // PY-21938
  @Test
  public void testRenameMethodUsageDeclaredInPyi() {
    doMultiFileTest("someOtherMethodRenamed");
  }

  // PY-21938
  @Test
  public void testRenameMethodDeclaredInPyi() {
    doMultiFileTest("someOtherMethodRenamed", "a.pyi");
  }

  // PY-21937
  @Test
  public void testRenameBothPyFileAndStub() {
    doMultiFileTest("bar.pyi");
  }

  // PY-29898
  @Test
  public void testRenameDataclassAttributeAndKeywordArgument() {
    doTest("y");
  }

  // PY-48012
  @Test
  public void testRenameKeywordParameter() {
    doTest("bar");
  }

  // PY-55231
  @Test
  public void testRenameKeywordArgumentConstructorParameter() {
    doTest("taram");
  }

  // PY-63373
  @Test
  public void testRenameTypeAliasFromItsDefinition() {
    doTest("Renamed");
  }

  // PY-63373
  @Test
  public void testRenameTypeAliasFromItsUsage() {
    doTest("Renamed");
  }

  // PY-17733
  @Test
  public void testRenameClassAttributeDefinedInClassMethod() {
    doTest("renamed");
  }

  // PY-79967
  @Test
  public void testRenameVariableInTStringWithHTMLInjection() {
    doTest("username");
  }

  // PY-79967
  @Test
  public void testRenameVariableInSimpleTemplateString() {
    doTest("username");
  }

  private void renameWithDocStringFormat(DocStringFormat format, final String newName) {
    py.get().runWithDocStringFormat(format, () -> doTest(newName));
  }

  private void doUnsupportedOperationTest() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile(RENAME_DATA_PATH + py.get().getTestName(true) + ".py");
    try {
      EdtTestUtil.runInEdtAndWait(() -> myFixture.renameElementAtCaret("renamed"));
    }
    catch (RuntimeException e) {
      if (e.getCause() instanceof IncorrectOperationException) {
        return;
      }
    }
    fail();
  }

  private void doRenameConflictTest(String newName, String expectedConflict) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile(RENAME_DATA_PATH + py.get().getTestName(true) + ".py");
    try {
      EdtTestUtil.runInEdtAndWait(() -> myFixture.renameElementAtCaret(newName));
    }
    catch (BaseRefactoringProcessor.ConflictsInTestsException ex) {
      assertEquals(expectedConflict, ex.getMessage());
      return;
    }
    fail("Expected conflict not reported");
  }

  private void doTest(final String newName) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile(RENAME_DATA_PATH + py.get().getTestName(true) + ".py");
    EdtTestUtil.runInEdtAndWait(() -> myFixture.renameElementAtCaret(newName));
    myFixture.checkResultByFile(RENAME_DATA_PATH + py.get().getTestName(true) + "_after.py");
  }

  private void doMultiFileTest(String newName) {
    doMultiFileTest(newName, "a.py");
  }

  private void doMultiFileTest(String newName, String entryFileName) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = py.get().getTestName(true);
    final VirtualFile dir1 = myFixture.copyDirectoryToProject(RENAME_DATA_PATH + testName + "/before", "");
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(myFixture.getProject()).commitAllDocuments());
    myFixture.configureFromTempProjectFile(entryFileName);
    EdtTestUtil.runInEdtAndWait(() -> myFixture.renameElementAtCaret(newName));
    VirtualFile dir2 = PyTestFixture.getVirtualFileByName(PythonTestUtil.getTestDataPath() + "/" + RENAME_DATA_PATH + testName + "/after");
    try {
      EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.assertDirectoriesEqual(dir2, dir1));
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }
}
