// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.codeInsight.TargetElementUtil;
import com.intellij.idea.TestFor;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.search.LocalSearchScope;
import com.intellij.psi.search.searches.DefinitionsScopedSearch;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.usageView.UsageInfo;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.allure.Components;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyAssignmentStatement;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyReferenceExpression;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.psi.impl.references.PyQualifiedReference;
import com.jetbrains.python.psi.search.PyDefinitionsSearch;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixture.fixme;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Components.FindUsages
@Layers.Functional
public class PyFindUsagesTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testInitUsages() {   // PY-292
    final Collection<UsageInfo> usages = py.get().getFixture().testFindUsages("findUsages/InitUsages.py");
    assertEquals(1, usages.size());
  }

  @Test
  public void testClassUsages() {   // PY-774
    final Collection<UsageInfo> usages = py.get().getFixture().testFindUsages("findUsages/ClassUsages.py");
    assertUsages(usages, "c = <caret>Cow()");
  }

  @Test
  public void testReassignedLocalUsages() { // PY-527
    final Collection<UsageInfo> usages = py.get().getFixture().testFindUsages("findUsages/ReassignedLocalUsages.py");
    assertEquals(3, usages.size());
  }

  @Test
  public void testImplicitlyResolvedUsages() {
    final Collection<UsageInfo> usages = py.get().getFixture().testFindUsages("findUsages/ImplicitlyResolvedUsages.py");
    assertEquals(1, usages.size());
  }
  @Test
  public void testImplicitlyResolvedFieldUsages() {
    final Collection<UsageInfo> usages = py.get().getFixture().testFindUsages("findUsages/ImplicitlyResolvedFieldUsages.py");
    assertEquals(2, usages.size());
  }

  @Test
  public void testQualifiedVsUnqualifiedUsages() {  // PY-939
    final Collection<UsageInfo> usages = py.get().getFixture().testFindUsages("findUsages/QualifiedVsUnqualifiedUsages.py");
    assertEquals(1, usages.size());
  }

  @Test
  public void testGlobalUsages() { // PY-1167
    final Collection<UsageInfo> usages = py.get().getFixture().testFindUsages("findUsages/GlobalUsages.py");
    assertEquals(4, usages.size());
  }

  @Test
  public void testGlobalUsages2() { // PY-1167
    final Collection<UsageInfo> usages = py.get().getFixture().testFindUsages("findUsages/GlobalUsages2.py");
    assertEquals(3, usages.size());
  }

  @Test
  public void testNonGlobalUsages() { // PY-1179
    final Collection<UsageInfo> usages = py.get().getFixture().testFindUsages("findUsages/NonGlobalUsages.py");
    assertUsages(usages, "<caret>a = 0");
  }

  @Test
  public void testLambdaParameter() {
    final Collection<UsageInfo> usages = py.get().getFixture().testFindUsages("findUsages/LambdaParameter.py");
    assertUsages(usages, "<caret>parm+1");
  }

  @Test
  public void testUnresolvedClassInit() {   // PY-1450
    final Collection<UsageInfo> usages = py.get().getFixture().testFindUsages("findUsages/UnresolvedClassInit.py");
    assertUsages(usages);
  }

  @Test
  public void testImports() {  // PY-1514
    final Collection<UsageInfo> usages = py.get().getFixture().testFindUsages("findUsages/Imports.py");
    assertUsages(usages, "import <caret>re", "<caret>re.compile");
  }

  @Test
  public void testNestedFunctions() {  // PY-3118
    final Collection<UsageInfo> usages = doTest();
    assertUsages(usages, "<caret>bar = {}", "<caret>bar = []", "enumerate(<caret>bar)");
  }

  private Collection<UsageInfo> doTest() {
    return py.get().getFixture().testFindUsages("findUsages/" + py.get().getTestName(false) + ".py");
  }

  private void assertUsages(Collection<UsageInfo> usages, String... usageTexts) {
    assertEquals(usageTexts.length, usages.size());
    List<UsageInfo> sortedUsages = new ArrayList<>(usages);
    ReadAction.runBlocking(() -> {
      Collections.sort(sortedUsages, Comparator.comparingInt(o -> o.getElement().getTextRange().getStartOffset()));
    });
    for (int i = 0; i < usageTexts.length; i++) {
      assertSameUsage(usageTexts[i], sortedUsages.get(i));
    }
  }

  private void assertSameUsage(String usageText, UsageInfo usageInfo) {
    int pos = usageText.indexOf("<caret>");
    assert pos >= 0;
    usageText = usageText.replace("<caret>", "");
    final int startIndex = ReadAction.computeBlocking(() -> usageInfo.getElement().getTextOffset() + usageInfo.getRangeInElement().getStartOffset() - pos);
    assertEquals(usageText, py.get().getFixture().getFile().getText().substring(startIndex, startIndex + usageText.length()));
  }

  @Test
  public void testReassignedInstanceAttribute() {  // PY-4338
    final Collection<UsageInfo> usages = py.get().getFixture().testFindUsages("findUsages/ReassignedInstanceAttribute.py");
    assertEquals(5, usages.size());
  }

  @Test
  public void testReassignedClassAttribute() {  // PY-4338
    final Collection<UsageInfo> usages = py.get().getFixture().testFindUsages("findUsages/ReassignedClassAttribute.py");
    assertEquals(6, usages.size());
  }
  
  @Test
  public void testWrappedMethod() { // PY-5458
    final Collection<UsageInfo> usages = py.get().getFixture().testFindUsages("findUsages/WrappedMethod.py");
    assertUsages(usages, "MyClass.<caret>testMethod",
                 "<caret>testMethod = staticmethod(testMethod)",
                 "testMethod = staticmethod(<caret>testMethod)");
  }

  // PY-7348
  @Test
  public void testNamespacePackageUsages() {
    py.get().runWithLanguageLevel(
      LanguageLevel.PYTHON34,
      () -> {
        final Collection<UsageInfo> usages = findMultiFileUsages("a.py");
        assertEquals(3, usages.size());
      }
    );
  }

  @Test
  public void testNameShadowing() {  // PY-6241
    final Collection<UsageInfo> usages = py.get().getFixture().testFindUsages("findUsages/NameShadowing.py");
    assertEquals(2, usages.size());
  }

  @Test
  public void testConditionalFunctions() {  // PY-1448
    final Collection<UsageInfo> usages = py.get().getFixture().testFindUsages("findUsages/ConditionalFunctions.py");
    assertEquals(3, usages.size());
  }

  // PY-8604
  @Test
  public void testOuterVariableInGeneratorPy2() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON27,
                         () -> assertEquals(4, py.get().getFixture().testFindUsages("findUsages/OuterVariableInGenerator.py").size()));
  }

  // PY-8604
  @Test
  public void testOuterVariableInGeneratorPy3() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON34,
                         () -> assertEquals(4, py.get().getFixture().testFindUsages("findUsages/OuterVariableInGenerator.py").size()));
  }

  // PY-18808
  @Test
  public void testOuterVariableInListComprehensionPy2() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON27,
                         () -> assertEquals(4, py.get().getFixture().testFindUsages("findUsages/OuterVariableInListComprehension.py").size()));
  }

  // PY-18808
  @Test
  public void testOuterVariableInListComprehensionPy3() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON34,
                         () -> assertEquals(4, py.get().getFixture().testFindUsages("findUsages/OuterVariableInListComprehension.py").size()));
  }

  @Test
  public void testOverrideVariableByTupleInComprehensionPy2() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> {
      assertEquals(3, myFixture.testFindUsages("findUsages/OverrideVariableByTupleInComprehension1.py").size());
      assertEquals(3, myFixture.testFindUsages("findUsages/OverrideVariableByTupleInComprehension2.py").size());
    });
  }

  @Test
  public void testOverrideVariableByTupleInComprehensionPy3() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON34, () -> {
      assertEquals(1, myFixture.testFindUsages("findUsages/OverrideVariableByTupleInComprehension1.py").size());
      assertEquals(2, myFixture.testFindUsages("findUsages/OverrideVariableByTupleInComprehension2.py").size());
    });
  }

  @Test
  public void testOverrideVariableInComprehensionPy2() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> {
      assertEquals(3, myFixture.testFindUsages("findUsages/OverrideVariableInComprehension1.py").size());
      assertEquals(3, myFixture.testFindUsages("findUsages/OverrideVariableInComprehension2.py").size());
    });
  }

  @Test
  public void testOverrideVariableInComprehensionPy3() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON34, () -> {
      assertEquals(1, myFixture.testFindUsages("findUsages/OverrideVariableInComprehension1.py").size());
      assertEquals(2, myFixture.testFindUsages("findUsages/OverrideVariableInComprehension2.py").size());
    });
  }

  // PY-26006
  @Test
  public void testFunctionUsagesWithSameNameDecorator() {
    assertThat(py.get().getFixture().testFindUsages("findUsages/FunctionUsagesWithSameNameDecorator.py")).isEmpty();
  }

  // PY-27004
  @Test
  public void testConstImportedFromAnotherFile() {
    assertEquals(5,
                 py.get().getFixture().testFindUsages("findUsages/ConstImportedFromAnotherFileDefiner.py", "findUsages/ConstImportedFromAnotherFile.py")
                   .size());
  }

  // PY-26881
  @Test
  public void testFunctionHasPyiStub() {
    final Collection<UsageInfo> usages = findMultiFileUsages("lib.py");
    assertEquals(2, usages.size());
  }

  // PY-26881
  @Test
  public void testClassHasPyiStub() {
    final Collection<UsageInfo> usages = findMultiFileUsages("parent.py");
    assertEquals(2, usages.size());
  }

  // PY-26881
  @Test
  public void testClassAttributeHasPyiStub() {
    final Collection<UsageInfo> usages = findMultiFileUsages("parent.py");
    assertEquals(3, usages.size());
  }

  // PY-26881
  @Test
  public void testChildClassAttributeHasPyiStub() {
    final Collection<UsageInfo> usages = findMultiFileUsages("child.py");
    assertEquals(2, usages.size());
  }

  @TestFor(issues = "PY-91608")
  @Test
  public void testModuleInLazyModules() {
    final Collection<UsageInfo> usages = findMultiFileUsages("main.py");
    assertEquals(2, usages.size());
    assertTrue(ContainerUtil.exists(usages, u -> "helper.py".equals(u.getFile().getName())));
  }

  @TestFor(issues = "PY-92744", classes = PyQualifiedReference.class)
  @Test
  public void testQualifiedUsageOfGlobalAssignedInFunction() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final PsiFile b = myFixture.addFileToProject("b.py", """
      import a
      print(a.counter)
      """);
    myFixture.configureFromExistingVirtualFile(myFixture.addFileToProject("a.py", """
      def init():
          global counter
          counter = 0
      """).getVirtualFile());
    final PyFile a = (PyFile)myFixture.getFile();
    final PyAssignmentStatement assignment = ReadAction.computeBlocking(() -> (PyAssignmentStatement)a.findTopLevelFunction("init").getStatementList().getStatements()[1]);
    final PyTargetExpression target = ReadAction.computeBlocking(() -> (PyTargetExpression)assignment.getTargets()[0]);
    final PyReferenceExpression usage =
      ReadAction.computeBlocking(() -> ContainerUtil.find(PsiTreeUtil.findChildrenOfType(b, PyReferenceExpression.class), e -> "counter".equals(e.getName())));
    assertNotNull(usage);

    fixme("PY-92744 a qualified reference to a global assigned in a function is unresolved", AssertionError.class, "but was: <null>",
          () -> ReadAction.runBlocking(() -> assertEquals(target, usage.getReference().resolve())));
    fixme("PY-92744 find usages misses a qualified usage of a global assigned in a function", AssertionError.class,
          "but was: <[a.py, a.py]>",
          () -> assertEquals(List.of("a.py", "a.py", "b.py"),
                             ContainerUtil.sorted(ContainerUtil.map(myFixture.findUsages(target), info -> info.getFile().getName()))));
  }

  @TestFor(issues = "PY-92745", classes = PyDefinitionsSearch.class)
  @Test
  public void testDefinitionsSearchHonoursLocalScope() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.addFileToProject("b.py", """
      from a import Base

      class Child(Base):
          pass
      """);
    myFixture.configureFromExistingVirtualFile(myFixture.addFileToProject("a.py", """
      class Base:
          pass
      """).getVirtualFile());
    final PyFile file = (PyFile)myFixture.getFile();
    final PyClass base = ReadAction.computeBlocking(() -> file.findTopLevelClass("Base"));
    fixme("PY-92745 the definitions search ignores the search scope", AssertionError.class, "expected: <[]> but was: <[Child]>",
          () -> assertEquals(List.of(),
                             ReadAction.computeBlocking(() -> ContainerUtil.map(DefinitionsScopedSearch.search(base, new LocalSearchScope(file), true).findAll(),
                                                                                e -> ((PyClass)e).getName()))));
  }

  private Collection<UsageInfo> findMultiFileUsages(String filename) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = py.get().getTestName(false);
    myFixture.copyDirectoryToProject("findUsages/" + testName, "");
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(myFixture.getProject()).commitAllDocuments());
    myFixture.configureFromTempProjectFile(filename);
    final int flags = TargetElementUtil.ELEMENT_NAME_ACCEPTED | TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED;
    final PsiElement element = ReadAction.computeBlocking(() -> TargetElementUtil.findTargetElement(myFixture.getEditor(), flags));
    assertNotNull(element);
    return myFixture.findUsages(element);
  }
}
