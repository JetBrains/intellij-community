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

import com.intellij.testFramework.FileBasedArgumentProvider;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import org.jetbrains.annotations.NotNull;

import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;

@TestDataPath("$PROJECT_ROOT/community/platform/platform-tests/testData/editor/matchBrace")
public class MatchBraceBlockCaretTest extends MatchBraceTest {
  /**
   * {@link FileBasedArgumentProvider} finds this method by its name in this class, and calls it on a new instance of the class.
   */
  private static @NotNull String getTestDataPath() {
    return PlatformTestUtil.getPlatformTestDataPath() + "editor/matchBrace/";
  }

  @Override
  protected void executeAction(@NotNull CodeInsightTestFixture fixture, @NotNull String actionId) {
    runInEdtAndWait(() -> fixture.getEditor().getSettings().setBlockCursor(true));
    super.executeAction(fixture, actionId);
  }


  @NotNull
  @Override
  protected String getAnswersSuffix() {
    return "-after-block.";
  }
}
