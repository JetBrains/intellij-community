// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.idea.TestFor;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.impl.source.PsiFileImpl;
import com.intellij.testFramework.ExtensionTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ref.GCWatcher;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.inspections.PyDeprecationInspection;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.psi.impl.PyDeprecationProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixture.assertNotParsed;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Inspections
@Layers.Functional
public class PyDeprecationTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @BeforeEach
  void setUp() {
    py.get().getFixture().setCaresAboutInjection(false);
  }

  @Test
  public void testFunction() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText(PythonFileType.INSTANCE,
                              """
                                def getstatus(file):
                                    ""\"Return output of "ls -ld <file>" in a string.""\"
                                    import warnings
                                    warnings.warn("commands.getstatus() is deprecated", DeprecationWarning, 2)
                                    return getoutput('ls -ld' + mkarg(file))""");
    PyFunction getstatus = ReadAction.computeBlocking(() -> ((PyFile) myFixture.getFile()).findTopLevelFunction("getstatus"));
    assertEquals("commands.getstatus() is deprecated", getstatus.getDeprecationMessage());
  }

  @Test
  public void testFunctionStub() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("deprecation/functionStub.py");
    PyFile file = (PyFile)myFixture.getFile();
    ReadAction.runBlocking(() -> assertEquals("commands.getstatus() is deprecated", file.findTopLevelFunction("getstatus").getDeprecationMessage()));
    GCWatcher.tracking(ReadAction.computeBlocking(() -> file.findTopLevelFunction("getstatus")), ((PsiFileImpl)file).getTreeElement()).ensureCollected();
    assertNotParsed(file);
    
    ReadAction.runBlocking(() -> assertEquals("commands.getstatus() is deprecated", file.findTopLevelFunction("getstatus").getDeprecationMessage()));
    assertNotParsed(file);
  }

  @TestFor(issues = "PY-89345")
  @Test
  public void testDeprecationFromProvider() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    PyDeprecationProvider provider = (element, _) ->
      element instanceof PyTargetExpression target && "legacy".equals(target.getName()) ? "Use current instead" : null;
    ExtensionTestUtil.maskExtensions(PyDeprecationProvider.Companion.getEP_NAME(), List.of(provider), py.get().getTestRootDisposable());
    myFixture.enableInspections(PyDeprecationInspection.class);
    myFixture.configureByText(PythonFileType.INSTANCE,
                              """
                                class A:
                                    legacy = 1
                                    current = 2

                                A().<warning descr="Use current instead">legacy</warning>
                                A().current""");
    myFixture.checkHighlighting(true, false, false);
  }

  @Test
  public void testDeprecatedAsFallback() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyDeprecationInspection.class);
    myFixture.configureByFiles("deprecation/deprecatedAsFallback.py", "deprecation/tmp.py");
    myFixture.checkHighlighting(true, false, false);
  }

  @Test
  public void testDeprecatedFallback2() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyDeprecationInspection.class);
    myFixture.configureByFiles("deprecation/deprecatedFallback2.py", "deprecation/tmp.py", "deprecation/deprecatedAsFallback.py");
    myFixture.checkHighlighting(true, false, false);
  }

  @Test
  public void testDeprecatedProperty() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyDeprecationInspection.class);
    myFixture.configureByFile("deprecation/deprecatedProperty.py");
    myFixture.checkHighlighting(true, false, false);
  }

  @Test
  public void testDeprecatedImport() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyDeprecationInspection.class);
    myFixture.configureByFiles("deprecation/deprecatedImport.py", "deprecation/deprecatedModule.py");
    myFixture.checkHighlighting(true, false, false);
  }

  @Test
  public void testFileStub() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("deprecation/deprecatedModule.py");
    PyFile file = (PyFile)myFixture.getFile();
    ReadAction.runBlocking(() -> assertEquals("the deprecated module is deprecated; use a non-deprecated module instead", file.getDeprecationMessage()));
    GCWatcher.tracking(ReadAction.computeBlocking(() -> ((PsiFileImpl)file).getStub()), ((PsiFileImpl)file).getTreeElement()).ensureCollected();

    assertNotParsed(file);

    ReadAction.runBlocking(() -> assertEquals("the deprecated module is deprecated; use a non-deprecated module instead", file.getDeprecationMessage()));
    assertNotParsed(file);
  }

  // PY-38101
  @Test
  public void testDeprecatedElementInPyi() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyDeprecationInspection.class);
    myFixture.copyDirectoryToProject("deprecation/deprecatedElementInPyi", "");
    myFixture.configureByFile("a.py");
    myFixture.checkHighlighting(true, false, false);
  }

  @Test
  public void testDeprecatedClass() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyDeprecationInspection.class);
    myFixture.copyDirectoryToProject("deprecation/deprecatedClass", "");
    myFixture.configureByFile("deprecatedClass.py");
    myFixture.checkHighlighting(true, false, false);
  }

  @Test
  public void testFqnDecorator() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyDeprecationInspection.class);
    myFixture.configureByFile("deprecation/fqnDeprecation.py");
    myFixture.checkHighlighting(true, false, false);
  }

  @Test
  public void testDeprecatedMethod() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyDeprecationInspection.class);
    myFixture.configureByFile("deprecation/deprecatedMethod.py");
    myFixture.checkHighlighting(true, false, false);
  }

  @Test
  public void testDeprecatedAdd() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyDeprecationInspection.class);
    myFixture.configureByFile("deprecation/deprecatedAdd.py");
    myFixture.checkHighlighting(true, false, false);
  }

  @Test
  public void testDeprecatedFromTypingExtension() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyDeprecationInspection.class);
    myFixture.configureByFile("deprecation/deprecatedFromTypingExtension.py");
    myFixture.checkHighlighting(true, false, false);
  }

  @Test
  public void testDeprecatedWithSeveralArguments() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyDeprecationInspection.class);
    myFixture.configureByFile("deprecation/deprecatedWithSeveralArguments.py");
    myFixture.checkHighlighting(true, false, false);
  }

  @Test
  public void testStubAndPyFile() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyDeprecationInspection.class);
    myFixture.configureByFiles("deprecation/usingDeprecatedMethod.py", "deprecation/deprecatedLibrary.py", "deprecation/deprecatedLibrary.pyi");
    myFixture.checkHighlighting(true, false, false);
  }

  @Test
  public void testCustomDeprecatedAnnotation() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyDeprecationInspection.class);
    myFixture.configureByFile("deprecation/customDeprecatedAnnotation.py");
    myFixture.checkHighlighting(true, false, false);
  }

  @Test
  public void testAbcDeprecatedAbstracts() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyDeprecationInspection.class);
    myFixture.configureByFile("deprecation/abcDeprecatedAbstracts.py");
    myFixture.checkHighlighting(true, false, false);
  }

  // PY-80625
  @Test
  public void testDeprecatedOverloadedCallee() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyDeprecationInspection.class);
    myFixture.configureByFile("deprecation/deprecatedOverloadedCallee.py");
    myFixture.checkHighlighting(true, false, false);
  }

  // PY-80625
  @Test
  public void testDeprecatedPropertyAugAssign() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyDeprecationInspection.class);
    myFixture.configureByFile("deprecation/deprecatedPropertyAugAssign.py");
    myFixture.checkHighlighting(true, false, false);
  }

  // PY-80625
  @Test
  public void testDeprecatedCallableInstance() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyDeprecationInspection.class);
    myFixture.configureByFile("deprecation/deprecatedCallableInstance.py");
    myFixture.checkHighlighting(true, false, false);
  }

  // PY-80625
  @Test
  public void testDeprecatedFunctionReference() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyDeprecationInspection.class);
    myFixture.configureByFile("deprecation/deprecatedFunctionReference.py");
    myFixture.checkHighlighting(true, false, false);
  }

  // PY-80625
  @Test
  public void testDeprecatedAugAssignAdd() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyDeprecationInspection.class);
    myFixture.configureByFile("deprecation/deprecatedAugAssignAdd.py");
    myFixture.checkHighlighting(true, false, false);
  }

  // PY-80625
  @Test
  public void testDeprecatedInDefiningModule() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyDeprecationInspection.class);
    myFixture.configureByFile("deprecation/deprecatedInDefiningModule.py");
    myFixture.checkHighlighting(true, false, false);
  }

  // PY-80625
  @Test
  public void testDeprecatedProtocolMethod() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyDeprecationInspection.class);
    myFixture.configureByFile("deprecation/deprecatedProtocolMethod.py");
    myFixture.checkHighlighting(true, false, false);
  }

  @TestFor(issues = "PY-83189")
  @Test
  public void testDeprecatedMemberInPyiNotParsed() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyDeprecationInspection.class);
    myFixture.copyDirectoryToProject("deprecation/deprecatedMemberInPyiNotParsed", "");
    myFixture.configureByFile("main.py");
    myFixture.checkHighlighting(true, false, false);
    py.get().assertProjectFilesNotParsed(myFixture.getFile());
  }

  // PY-80732
  @Test
  public void testDeprecatedOverloadWithArgs() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(PyDeprecationInspection.class);
    myFixture.copyDirectoryToProject("deprecation/deprecatedOverloadWithArgs", "");
    myFixture.configureByFile("main.py");
    myFixture.checkHighlighting(true, false, false);
  }
}
