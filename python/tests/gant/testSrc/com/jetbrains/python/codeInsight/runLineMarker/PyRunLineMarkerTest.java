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
package com.jetbrains.python.codeInsight.runLineMarker;

import com.intellij.codeInsight.daemon.LineMarkerInfo;
import com.intellij.codeInsight.daemon.impl.LineMarkersPass;
import com.intellij.execution.lineMarker.RunLineMarkerProvider;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ThreeState;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Unmodifiable;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/codeInsight/runLineMarker")
@Subsystems.CodeInsight
@Layers.Functional
public class PyRunLineMarkerTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py =
    pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/codeInsight/runLineMarker/");

  @Test
  public void testRunnableMain() {
    List<LineMarkerInfo<?>> infos = getInfos("runnable.py");
    assertEquals(1, infos.size(), "Wrong number of line markers");
    LineMarkerInfo<?> lineMarkerInfo = infos.get(0);
    PsiElement elementWithInfo = ReadAction.computeBlocking(() -> lineMarkerInfo.getElement());
    assertNotNull(elementWithInfo);
    ReadAction.runBlocking(() -> assertTrue(elementWithInfo.getParent().getText().startsWith("if")));
    assertEquals(ThreeState.YES, RunLineMarkerProvider.hadAnythingRunnable(py.get().getFixture().getFile().getVirtualFile()));
  }

  @Test
  public void testWithManyIfs() {
    List<LineMarkerInfo<?>> infos = getInfos("runnable_with_ifs.py");
    assertEquals(1, infos.size(), "There should be only one marker");
    assertEquals(ThreeState.YES, RunLineMarkerProvider.hadAnythingRunnable(py.get().getFixture().getFile().getVirtualFile()));
  }

  @Test
  public void testNotRunnable() {
    assertEquals(0, getInfos("not_runnable.py").size());
    assertEquals(ThreeState.UNSURE, RunLineMarkerProvider.hadAnythingRunnable(py.get().getFixture().getFile().getVirtualFile()));
  }

  @Test
  public void testIncorrectName() {
    List<LineMarkerInfo<?>> infos = getInfos("wrong_spelling.py");
    assertThat(infos).as("Should not be runnable").isEmpty();
  }

  private @Unmodifiable List<LineMarkerInfo<?>> getInfos(String fileName) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile(fileName);
    myFixture.doHighlighting();
    @NotNull Document document = myFixture.getEditor().getDocument();
    return LineMarkersPass.getDisplayedLineMarkers(document, myFixture.getProject());
  }
}
