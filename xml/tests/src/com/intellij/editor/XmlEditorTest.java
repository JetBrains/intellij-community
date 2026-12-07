/*
 * Copyright 2000-2015 JetBrains s.r.o.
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
package com.intellij.editor;

import com.intellij.application.options.CodeStyle;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.psi.codeStyle.CodeStyleSettingsManager;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.tools.ide.metrics.benchmark.Benchmark;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.File;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@TestApplication
public class XmlEditorTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  private String getTestFilePath(boolean isOriginal) {
    return "/xml/tests/testData/editor/" + PlatformTestUtil.getTestName(testMethodName, true) + (isOriginal ? ".xml" : "_after.xml") ;
  }

  @Test
  @PerformanceUnitTest
  public void testEnterPerformance() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(getTestFilePath(true));
    Editor editor = myFixture.getEditor();
    EdtTestUtil.runInEdtAndWait(() -> {
      for (int i = 0; i < 3; i++) {
        EditorTestUtil.performTypingAction(editor, '\n');
      }
    });
    Benchmark.newBenchmark("Xml editor enter", () -> EdtTestUtil.runInEdtAndWait(() -> {
      for (int i = 0; i < 3; i ++) {
        EditorTestUtil.performTypingAction(editor, '\n');
      }
    })).warmupIterations(0).attempts(1).runAsStressTest().start();
    myFixture.checkResultByFile(getTestFilePath(false));
  }

  @Test
  public void testHardWrap() {
    codeInsightFixture.get().configureByText("a.xml",
                          """
                            <!DOCTYPE svg PUBLIC "-//W3C//DTD SVG 1.1//EN" "http://www.w3.org/Graphics/SVG/1.1/DTD/svg11.dtd">
                            <svg version="1.1" id="Layer_1" xmlns="http://www.w3.org/2000/svg">
                            <g>
                                    <path clip-path="url(#SVGID_2_)" fill="#ffffff" stroke="<selection>#000000</selection>" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" stroke-miterlimit="10" d="M19.333,8.333V12c0,1.519-7.333,4-7.333,4s-7.333-2.481-7.333-4V8.333"/>
                            </g>
                            </svg>""");

    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    Project project = myFixture.getProject();
    Editor editor = myFixture.getEditor();
    EdtTestUtil.runInEdtAndWait(() -> CodeStyle.doWithTemporarySettings(
      project,
      CodeStyle.getSettings(project),
      clone -> {
        clone.WRAP_WHEN_TYPING_REACHES_RIGHT_MARGIN = true;
        CodeStyleSettingsManager.getInstance(project).notifyCodeStyleSettingsChanged();
        EditorTestUtil.performTypingAction(editor, 'x');
      }
    ));
    myFixture.checkResult("""
                        <!DOCTYPE svg PUBLIC "-//W3C//DTD SVG 1.1//EN" "http://www.w3.org/Graphics/SVG/1.1/DTD/svg11.dtd">
                        <svg version="1.1" id="Layer_1" xmlns="http://www.w3.org/2000/svg">
                        <g>
                                <path clip-path="url(#SVGID_2_)" fill="#ffffff" stroke="x" stroke-width="2" stroke-linecap="round"\s
                                      stroke-linejoin="round" stroke-miterlimit="10" d="M19.333,8.333V12c0,1.519-7.333,4-7.333,4s-7.333-2.481-7.333-4V8.333"/>
                        </g>
                        </svg>""");
  }

  @Test
  public void testHardWrapInComment() {
    codeInsightFixture.get().configureByText("a.xml",
                          "<!-- Some very long and informative xml comment to trigger hard wrapping indeed. Too short? Dave, let me ask you something. Are hard wraps working? What do we live for? What ice-cream do you like? Who am I?????????????????????????????????????????????????????????????????????????????????????????????????<caret>-->");

    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    Project project = myFixture.getProject();
    Editor editor = myFixture.getEditor();
    EdtTestUtil.runInEdtAndWait(() -> CodeStyle.doWithTemporarySettings(
      project,
      CodeStyle.getSettings(project),
      clone -> {
        clone.WRAP_WHEN_TYPING_REACHES_RIGHT_MARGIN = true;
        CodeStyleSettingsManager.getInstance(project).notifyCodeStyleSettingsChanged();

        EditorTestUtil.performTypingAction(editor, '?');
      }
    ));
    myFixture.checkResult("<!-- Some very long and informative xml comment to trigger hard wrapping indeed. Too short? Dave, let me ask you \n" +
                      "something. Are hard wraps working? What do we live for? What ice-cream do you like? Who am I??????????????????????????????????????????????????????????????????????????????????????????????????-->");
  }

  private static @NotNull String getTestDataPath() {
    return PlatformTestUtil.getCommunityPath().replace(File.separatorChar, '/');
  }

}
