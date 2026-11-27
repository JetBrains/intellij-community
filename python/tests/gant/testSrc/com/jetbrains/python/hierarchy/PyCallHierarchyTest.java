/*
 * Copyright 2000-2014 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.jetbrains.python.hierarchy;

import com.intellij.codeInsight.TargetElementUtil;
import com.intellij.ide.hierarchy.HierarchyBrowserBaseEx;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.codeInsight.hierarchy.HierarchyViewTestFixture;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Components;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.hierarchy.call.PyCalleeFunctionTreeStructure;
import com.jetbrains.python.hierarchy.call.PyCallerFunctionTreeStructure;
import com.jetbrains.python.psi.PyFunction;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

/**
 * @author novokrest
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Components.CallHierarchy
@Layers.Functional
public class PyCallHierarchyTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  private static final String CALLER_VERIFICATION_SUFFIX = "_caller_verification.xml";
  private static final String CALLEE_VERIFICATION_SUFFIX = "_callee_verification.xml";

  private String getBasePath() {
    return "hierarchy/call/Static/" + py.get().getTestName(false);
  }

  private void configureByFiles(String ... fileNames) {
    String[] filePaths = new String[fileNames.length];
    int i = 0;
    for (String fileName: fileNames) {
      filePaths[i] = getBasePath() + "/" + fileName;
      i++;
    }
    py.get().getFixture().configureByFiles(filePaths);
  }

  private String getVerificationFilePath(final String suffix) {
    return py.get().getTestDataPath() + "/" + getBasePath() + "/" + py.get().getTestName(false) + suffix;
  }

  private String getVerificationCallerFilePath() {
    return getVerificationFilePath(CALLER_VERIFICATION_SUFFIX);
  }

  private String getVerificationCalleeFilePath() {
    return getVerificationFilePath(CALLEE_VERIFICATION_SUFFIX);
  }

  private void checkHierarchyTreeStructure(PyFunction function) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final PyCallerFunctionTreeStructure callerStructure = ReadAction.computeBlocking(() -> new PyCallerFunctionTreeStructure(myFixture.getProject(), function,
                                                                                            HierarchyBrowserBaseEx.SCOPE_PROJECT));
    ReadAction.runBlocking(() -> PlatformTestUtil.assertSameLinesWithFile(getVerificationCallerFilePath(), HierarchyViewTestFixture.dump(callerStructure, null, null,0)));
    final PyCalleeFunctionTreeStructure calleeStructure = ReadAction.computeBlocking(() -> new PyCalleeFunctionTreeStructure(myFixture.getProject(), function,
                                                                                            HierarchyBrowserBaseEx.SCOPE_PROJECT));
    ReadAction.runBlocking(() -> PlatformTestUtil.assertSameLinesWithFile(getVerificationCalleeFilePath(), HierarchyViewTestFixture.dump(calleeStructure, null, null,0)));
  }

  private void doTestCallHierarchy(String ... fileNames) {
    configureByFiles(fileNames);

    final PsiElement targetElement = ReadAction.computeBlocking(() -> TargetElementUtil
      .findTargetElement(py.get().getFixture().getEditor(),
                         TargetElementUtil.ELEMENT_NAME_ACCEPTED | TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED));
    assert targetElement != null : "Cannot find referenced element";
    assert targetElement instanceof PyFunction : "Referenced element is not PyFunction";

    PyFunction function = (PyFunction) targetElement;
    checkHierarchyTreeStructure(function);
  }

  @Test
  public void testSimple() {
    doTestCallHierarchy("main.py");
  }

  @Test
  public void testArgumentList() {
    doTestCallHierarchy("main.py", "file_1.py");
  }

  @Test
  public void testDefaultValue() {
    doTestCallHierarchy("main.py");
  }

  @Test
  public void testLambda() {
    doTestCallHierarchy("main.py", "file_1.py");
  }

  @Test
  public void testNestedCall() {
    doTestCallHierarchy("main.py", "file_1.py");
  }

  @Test
  public void testInheritance() {
    doTestCallHierarchy("main.py");
  }

  @Test
  public void testOverriddenMethod() {
    doTestCallHierarchy("main.py", "file_1.py");
  }

  @Test
  public void testInnerFunction() {
    doTestCallHierarchy("main.py");
  }

  @Test
  public void testConstructor() {
    doTestCallHierarchy("main.py");
  }

  @Test
  public void testParentheses() {
    doTestCallHierarchy("main.py", "file_1.py");
  }

  // PY-29841
  @Test
  public void testSuper() {
    doTestCallHierarchy("main.py");
  }

  // PY-52034
  @Test
  public void testQualifierDefinedInside() {
    doTestCallHierarchy("main.py");
  }

  // PY-21354
  @Test
  public void testMultipleCallsInOneMethod() {
    doTestCallHierarchy("main.py");
  }
}