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
import com.intellij.codeInsight.template.TemplateManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/codeInsight/liveTemplates/expanding")
@Subsystems.CodeInsight
@Layers.Functional
public class PyLiveTemplatesExpandingTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py =
    pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/codeInsight/liveTemplates/expanding/");

  @Test
  public void testIterableVariableFromImplicitImports() {
    doMultiFileTest();
  }

  private void doMultiFileTest() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject(py.get().getTestName(false), "");
    myFixture.configureByFile("a.py");
    myFixture.type("\t");
    myFixture.checkResultByFile(py.get().getTestName(false) + "/a_after.py");
  }

  @Test
  public void testTrimCommentStart() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText("a.py", "<caret>");

    TemplateManager manager = TemplateManager.getInstance(myFixture.getProject());
    Template template = manager.createTemplate("empty", "user", "$S$ comment $E$");
    template.addVariable("S", "commentStart()", "", false);
    template.addVariable("E", "commentEnd()", "", false);

    EdtTestUtil.runInEdtAndWait(() -> manager.startTemplate(myFixture.getEditor(), template));

    myFixture.checkResult("# comment ");
  }

  // PY-43889
  @Test
  public void testMainInDef() {
    doMultiFileTest();
  }

  // PY-43889
  @Test
  public void testMainInImport() {
    doMultiFileTest();
  }

  // PY-43889
  @Test
  public void testMainInMain() {
    doMultiFileTest();
  }

  // PY-43889
  @Test
  public void testMainTopLevel() {
    doMultiFileTest();
  }

  // PY-26060
  @Test
  public void testSuperTemplateWithPython2() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> {
      doMultiFileTest();
    });
  }

  // PY-26060
  @Test
  public void testSuperTemplateWithPython3() {
    py.get().runWithLanguageLevel(LanguageLevel.getLatest(), () -> {
      doMultiFileTest();
    });
  }

  // PY-36230
  @Test
  public void testPropertyDecoratorNoDuplicate() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText("a.py", "class MyClass:\n    @prop<caret>");
    myFixture.type("\t");
    myFixture.checkResult("class MyClass:\n    @property\n    def <caret>(self):\n        return ");
  }

  // PY-36230
  @Test
  public void testPropertyDecoratorNoAtSymbol() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText("a.py", "class MyClass:\n    prop<caret>");
    myFixture.type("\t");
    myFixture.checkResult("class MyClass:\n    @property\n    def <caret>(self):\n        return ");
  }

  // PY-41231
  @Test
  public void testIterableVariableWithTypeAnnotation() {
    doMultiFileTest();
  }
}
