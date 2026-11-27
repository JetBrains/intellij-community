// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ObjectUtils;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.codeInsight.PyCodeInsightSettings;
import com.jetbrains.python.codeInsight.override.PyMethodMember;
import com.jetbrains.python.codeInsight.override.PyOverrideImplementUtil;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.types.TypeEvalContext;
import com.jetbrains.python.pyi.PyiUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/override")
@Subsystems.Refactoring
@Layers.Functional
public class PyOverrideTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/override");

  private void doTest() {
    doTest(null);
  }

  private void doTest(@Nullable String subClassName, String @NotNull ... methodName) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFiles(py.get().getTestName(true) + ".py");
    doOverride(subClassName, methodName);
    myFixture.checkResultByFile(py.get().getTestName(true) + "_after.py", true);
  }

  private void doOverride(@Nullable String subClassName, String @NotNull ... methodNames) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    EdtTestUtil.runInEdtAndWait(() -> {
      TypeEvalContext typeEvalContext = TypeEvalContext.userInitiated(myFixture.getProject(), myFixture.getFile());
      PyClass subClass;
      if (subClassName == null) {
        subClass = ContainerUtil.getLastItem(((PyFile)myFixture.getFile()).getTopLevelClasses());
      }
      else {
        subClass = myFixture.findElementByText(subClassName, PyClass.class);
      }
      assertNotNull(subClass);
      List<PyFunction> methodsToOverride;
      if (methodNames.length == 0) {
        List<PyClass> ancestorClasses = subClass.getAncestorClasses(typeEvalContext);
        assertThat(ancestorClasses).isNotEmpty();
        methodsToOverride = Collections.singletonList(ancestorClasses.get(0).getMethods()[0]);
      }
      else {
        methodsToOverride = ContainerUtil.map(methodNames, name -> subClass.findMethodByName(name, true, typeEvalContext));
      }
      methodsToOverride.forEach(Assertions::assertNotNull);
      List<PyFunction> implToOverride = ContainerUtil.map(
        methodsToOverride, method -> ObjectUtils.chooseNotNull(PyiUtil.getImplementation(method, typeEvalContext), method)
      );
      PyOverrideImplementUtil.overrideMethods(myFixture.getEditor(), subClass, ContainerUtil.map(implToOverride, PyMethodMember::new), false);
    });
  }

  /**
   * Ensures loops in class hierarchy does not lead to SO
   */
  @Test
  public final void testCircle() {
    doTest();
  }

  @Test
  public void testOldStyleClassInPython2() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON27, this::doTest);
  }

  @Test
  public void testClassmethod() {
    doTest();
  }

  @Test
  public void testStaticMethod() {
    doTest();
  }

  @Test
  public void testNewStyleClassInPython2() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON27, this::doTest);
  }

  @Test
  public void testReturnValue() {  // PY-1537
    doTest();
  }

  @Test
  public void testClassmethodNewStyle() {  // PY-1811
    doTest();
  }

  @Test
  public void testIndent() {  // PY-1796
    doTest("B");
  }

  @Test
  public void testInnerClass() {  // PY-10976
    doTest("Inner");
  }

  @Test
  public void testInnerFunctionClass() {
    doTest("B");
  }

  @Test
  public void testQualified() {  // PY-2171
    doTest();
  }

  @Test
  public void testImplement() {
    doTest("B", "my_method");
  }

  // PY-4418
  @Test
  public void testProperty() {
    doTest();
  }

  // PY-11127
  @Test
  public void testOverriddenMethodRaisesNotImplementedError() {
    doTest();
  }

  // PY-11127
  @Test
  public void testOverriddenMethodRaisesNotImplementedErrorNoInstance() {
    doTest();
  }

  // PY-25906
  @Test
  public void testImplementationOrder() {
    doTest("Impl", "foo", "bar");
  }

  @Test
  public void testPy3k() {
    doTest();
  }

  // PY-15629
  @Test
  public void testStaticMethodPy3k() {
    doTest();
  }

  // PY-15629
  @Test
  public void testDunderNewPy3k() {
    doTest();
  }

  // PY-15629
  @Test
  public void testDunderNew() {
    doTest();
  }

  @Test
  public void testTypeAnnotations() {  // PY-2547
    doTest();
  }

  @Test
  public void testReturnAnnotation() {  // PY-2690
    doTest();
  }

  // PY-18553
  @Test
  public void testImportsForTypeAnnotations1() {
    doTestImportsForTypeAnnotations();
  }

  @Test
  public void testImportsForTypeAnnotations2() {
    doTestImportsForTypeAnnotations();
  }

  @Test
  public void testImportsForTypeAnnotations3() {
    doTestImportsForTypeAnnotations();
  }

  private void doTestImportsForTypeAnnotations() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFiles(py.get().getTestName(true) + ".py", py.get().getTestName(true) + "_import.py");
    doOverride(null);
    myFixture.checkResultByFile(py.get().getTestName(true) + "_after.py", true);
  }

  @Test
  public void testSingleStar() {  // PY-6455
    doTest();
  }

  @Test
  public void testStarArgs() {  // PY-6455
    doTest();
  }

  @Test
  public void testKwargs() {  // PY-7401
    doTest();
  }

  @Test
  public void testDocstring() {
    doTest();
  }

  // PY-10229
  @Test
  public void testInstanceCheck() {
    doTest("MyType", "__instancecheck__");
  }

  // PY-19312
  @Test
  public void testAsyncMethod() {
    doTest();
  }

  // PY-30287
  @Test
  public void testMethodWithOverloadsInTheSameFile() {
    doTest();
  }

  // PY-30287
  @Test
  public void testMethodWithOverloadsInAnotherFile() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFiles(py.get().getTestName(true) + ".py", py.get().getTestName(true) + "_parent.py");
    doOverride("B");
    myFixture.checkResultByFile(py.get().getTestName(true) + "_after.py", true);
  }

  // PY-35512
  @Test
  public void testPositionalOnlyParameters() {
    doTest("B");
  }

  // PY-34493
  @Test
  public void testAnnotationNotCopiedFromPyiStubs() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    PyCodeInsightSettings settings = PyCodeInsightSettings.getInstance();
    boolean old = settings.COPY_TYPE_ANNOTATIONS_FROM_STUBS;
    settings.COPY_TYPE_ANNOTATIONS_FROM_STUBS = false;
    try {
      myFixture.copyDirectoryToProject(py.get().getTestName(false), "");
      myFixture.configureByFile("main.py");
      doOverride(null);
      myFixture.checkResultByFile(py.get().getTestName(false) + "/main_after.py", true);
    }
    finally {
      settings.COPY_TYPE_ANNOTATIONS_FROM_STUBS = old;
    }
  }

  // PY-34493
  @Test
  public void testAnnotationsAreCopiedFromPyiStubToPyiStub() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject(py.get().getTestName(false), "");
    myFixture.configureByFile("main.pyi");
    doOverride(null);
    myFixture.checkResultByFile(py.get().getTestName(false) + "/main_after.pyi", true);
  }

  // PY-34493
  @Test
  public void testAnnotationsAreCopiedFromThirdPartyLibraries() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    py.get().runWithAdditionalClassEntryInSdkRoots(py.get().getTestName(false) + "/lib", () -> {
      myFixture.copyDirectoryToProject(py.get().getTestName(false) + "/src", "");
      myFixture.configureByFile("main.py");
      doOverride(null);
      myFixture.checkResultByFile(py.get().getTestName(false) + "/src/main_after.py", true);
    });
  }

  @Test
  public void testImportForParameterDefaultValue() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject(py.get().getTestName(false), "");
    myFixture.configureByFile("main.py");
    doOverride(null);
    myFixture.checkResultByFile(py.get().getTestName(false) + "/main_after.py", true);
  }
}
