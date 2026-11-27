/*
 * Copyright 2000-2016 JetBrains s.r.o.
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
package com.jetbrains.python.codeInsight.liveTemplates;

import com.intellij.codeInsight.template.Template;
import com.intellij.codeInsight.template.TemplateActionContext;
import com.intellij.codeInsight.template.TemplateContextType;
import com.intellij.codeInsight.template.TemplateManager;
import com.intellij.codeInsight.template.impl.InvokeTemplateAction;
import com.intellij.codeInsight.template.impl.TemplateContextTypes;
import com.intellij.codeInsight.template.impl.TemplateImpl;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.fixtures.CodeInsightTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.stream.Collectors;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/codeInsight/liveTemplates/context")
@Subsystems.CodeInsight
@Layers.Functional
public class PyLiveTemplatesContextTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py =
    pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/codeInsight/liveTemplates/context/");

  @Test
  public void testNotPython() {
    doTest(false, "html");
  }

  // PY-12212
  @Test
  public void testAfterDot() {
    doTest();
  }

  // PY-13076
  @Test
  public void testInComment() {
    doTest();
  }

  // PY-12349
  @Test
  public void testInStringLiteral() {
    doTest();
  }

  // PY-12395
  @Test
  public void testInParameterList() {
    doTest();
  }

  @Test
  public void testGeneral() {
    doTest(PythonTemplateContextType.General.class);
  }

  // PY-12396
  @Test
  public void testClass() {
    doTest(PythonTemplateContextType.Class.class, PythonTemplateContextType.General.class);
  }

  // PY-52162
  @Test
  public void testSurroundStringLiteral() {
    doTest(true, "py", PythonTemplateContextType.General.class, PythonTemplateContextType.TopLevel.class);
  }

  // PY-52162
  @Test
  public void testSurroundTemplateWithStringLiterals() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final TemplateManager templateManager = TemplateManager.getInstance(myFixture.getProject());
    final Template template = templateManager.createTemplate("pri", "Python", "print($SELECTION$)$END$");

    TemplateContextType context = TemplateContextTypes.getByClass(PythonTemplateContextType.General.class);
    assertNotNull(context);
    ((TemplateImpl)template).getTemplateContext().setEnabled(context, true);

    CodeInsightTestUtil.addTemplate(template, py.get().getTestRootDisposable());

    myFixture.configureByText("abc.py", "'test'<caret>");
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.getEditor().getSelectionModel().setSelection(0, 6);
      new InvokeTemplateAction((TemplateImpl)template, myFixture.getEditor(), myFixture.getProject(), new HashSet<>()).perform();
    });
    myFixture.checkResult("print('test')");
  }

  private void doTest(Class<? extends PythonTemplateContextType> @NotNull ... expectedContextTypes) {
    doTest(false, "py", expectedContextTypes);
  }

  private void doTest(boolean isSurrounding,
                      @NotNull String extension,
                      Class<? extends PythonTemplateContextType> @NotNull ... expectedContextTypes) {
    py.get().getFixture().configureByFile(py.get().getTestName(true) + "." + extension);

    final List<Class<? extends PythonTemplateContextType>> actualContextTypes =
      calculateEnabledContextTypes(isSurrounding, getRegisteredContextTypes());
    assertThat(actualContextTypes).containsExactlyInAnyOrder(expectedContextTypes);
  }

  @NotNull
  private List<Class<? extends PythonTemplateContextType>> calculateEnabledContextTypes(boolean isSurrounding, @NotNull List<PythonTemplateContextType> registeredContextTypes) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    return ReadAction.computeBlocking(() -> {
      TemplateActionContext context = TemplateActionContext.create(myFixture.getFile(), null, myFixture.getCaretOffset(), myFixture.getCaretOffset(), isSurrounding);
      return registeredContextTypes
        .stream()
        .filter(type -> type.isInContext(context))
        .map(PythonTemplateContextType::getClass)
        .sorted(Comparator.comparing(Class::getSimpleName))
        .collect(Collectors.toList());
    });
  }

  @NotNull
  private static List<PythonTemplateContextType> getRegisteredContextTypes() {
    return TemplateContextTypes.getAllContextTypes().stream()
      .filter(PythonTemplateContextType.class::isInstance)
      .map(PythonTemplateContextType.class::cast)
      .collect(Collectors.toList());
  }
}