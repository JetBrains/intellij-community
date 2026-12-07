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
package com.intellij.openapi.editor.actions;

import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.FileBasedArgumentProvider;
import com.intellij.testFramework.FileBasedTestCaseHelper;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ArgumentsSource;

import java.awt.Font;

import static com.intellij.openapi.editor.actions.EditorActionTestUtil.executeAction;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/platform/platform-tests/testData/editor/multiCaret")
public class EditorMultiCaretActionTest implements FileBasedTestCaseHelper {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  /**
   * {@link FileBasedArgumentProvider} finds this method by its name, and calls it on a new instance of the class.
   */
  private static @NotNull String getTestDataPath() {
    return PlatformTestUtil.getPlatformTestDataPath() + "editor/multiCaret/";
  }

  @BeforeEach
  void setUp() {
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  @ParameterizedTest(name = "{0}", quoteTextArguments = false)
  @ArgumentsSource(FileBasedArgumentProvider.class)
  public void testAction(String fileSuffix) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(getBeforeFileName(fileSuffix));
    runInEdtAndWait(() -> {
      myFixture.getEditor().getColorsScheme().setEditorFontName(Font.MONOSPACED);
      EditorTestUtil.setEditorVisibleSize(myFixture.getEditor(), 120, 20); // some actions require visible area to be defined, like EditorPageUp
    });
    executeAction(myFixture, getActionName(fileSuffix));
    myFixture.checkResultByFile(getAfterFileName(fileSuffix));
  }

  @Nullable
  @Override
  public String getFileSuffix(@NotNull String fileName) {
    int pos = fileName.indexOf("-before.");
    if (pos < 0) {
      return null;
    }
    return fileName.substring(0, pos) + '(' + fileName.substring(pos + 8) + ')';
  }

  private static String getBeforeFileName(String fileSuffix) {
    int pos = fileSuffix.indexOf('(');
    return fileSuffix.substring(0, pos) + "-before." + fileSuffix.substring(pos + 1, fileSuffix.length() - 1);
  }

  private static String getAfterFileName(String fileSuffix) {
    int pos = fileSuffix.indexOf('(');
    return fileSuffix.substring(0, pos) + "-after." + fileSuffix.substring(pos + 1, fileSuffix.length() - 1);
  }

  private static String getActionName(String fileSuffix) {
    return fileSuffix.split("[-(]")[0];
  }
}
