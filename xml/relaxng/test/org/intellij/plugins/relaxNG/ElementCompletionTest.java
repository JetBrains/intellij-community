/*
 * Copyright 2007 Sascha Weinreuter
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.intellij.plugins.relaxNG;

import com.intellij.application.options.editor.WebEditorOptions;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.intellij.plugins.testUtil.CopyFile;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.intellij.plugins.relaxNG.RelaxNgTestFixtureKt.relaxNgFixture;

@CopyFile("element-completion.rng")
@TestApplication
public class ElementCompletionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private final TestFixture<RelaxNgTestFixture> relaxNg = relaxNgFixture(codeInsightFixture, "completion");

  @Test
  public void testElementCompletionRoot() {
    relaxNg.get().doTestCompletion("element-completion-root.xml", "?xml version=\"1.0\" encoding=\"\" ?>", "bar", "baz", "completion-1", "completion-2", "completion-3", "foo", "x");
  }

  @Test
  public void testElementCompletion1() {
    relaxNg.get().doTestCompletion("element-completion-1.xml", new String[]{ "foo" });
  }

  @Test
  public void testElementCompletion2() {
    relaxNg.get().doTestCompletion("element-completion-2.xml", "foo", "bar", "baz");
  }

  @Test
  public void testElementCompletion3() {
    final WebEditorOptions options = WebEditorOptions.getInstance();
    final boolean oldValue = options.isAutomaticallyInsertRequiredAttributes();
    try {
      options.setAutomaticallyInsertRequiredAttributes(false);
      relaxNg.get().doTestCompletion("element-completion-3", "xml");
    }
    finally {
      options.setAutomaticallyInsertRequiredAttributes(oldValue);
    }
  }
}