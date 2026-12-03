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
package com.intellij.codeInsight.folding.impl;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.FoldRegion;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.util.Iterator;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightModuleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class FoldingUtilTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightModuleFixture(projectFixture);

  @Test
  public void testFoldTreeIterator() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("FoldTreeIterator.txt",
                              "abcdefghijklmnopqrstuvwxyz");
    EdtTestUtil.runInEdtAndWait(() -> {
      Editor editor = myFixture.getEditor();
      EditorTestUtil.addFoldRegion(editor, 0, 10, ".", true);
      EditorTestUtil.addFoldRegion(editor, 0, 5, ".", false);
      EditorTestUtil.addFoldRegion(editor, 1, 2, ".", true);
      EditorTestUtil.addFoldRegion(editor, 7, 10, ".", false);
      EditorTestUtil.addFoldRegion(editor, 10, 11, ".", true);

      StringBuilder b = new StringBuilder();
      Iterator<FoldRegion> it = FoldingUtil.createFoldTreeIterator(editor);
      while (it.hasNext()) {
        FoldRegion region = it.next();
        if (b.length() > 0) {
          b.append('|');
        }
        b.append(region.getStartOffset()).append(',').append(region.getEndOffset());
      }

      assertEquals("0,10|0,5|1,2|7,10|10,11", b.toString());
    });
  }
}