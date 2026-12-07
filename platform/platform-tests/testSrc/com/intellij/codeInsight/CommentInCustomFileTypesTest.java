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
package com.intellij.codeInsight;

import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;

@TestApplication
public class CommentInCustomFileTypesTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  @BeforeEach
  void setUp() {
    codeInsightFixture.get().setTestDataPath(PlatformTestUtil.getPlatformTestDataPath());
  }

  @Test
  public void testBlockComment() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("/codeInsight/commentInCustomFileType/block1.cs");
    performBlockCommentAction();
    myFixture.checkResultByFile("/codeInsight/commentInCustomFileType/block1_after.cs");

    myFixture.configureByFile("/codeInsight/commentInCustomFileType/block1_after.cs");
    performBlockCommentAction();
    myFixture.checkResultByFile("/codeInsight/commentInCustomFileType/block1_after2.cs");
  }

  @Test
  public void testLineComment() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("/codeInsight/commentInCustomFileType/line1.cs");
    performLineCommentAction();
    myFixture.checkResultByFile("/codeInsight/commentInCustomFileType/line1_after.cs");

    myFixture.configureByFile("/codeInsight/commentInCustomFileType/line2.cs");
    performLineCommentAction();
    myFixture.checkResultByFile("/codeInsight/commentInCustomFileType/line2_after.cs");
  }

  private void performBlockCommentAction() {
    codeInsightFixture.get().performEditorAction(IdeActions.ACTION_COMMENT_BLOCK);
  }

  private void performLineCommentAction() {
    codeInsightFixture.get().performEditorAction(IdeActions.ACTION_COMMENT_LINE);
  }
}
