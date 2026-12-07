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

import com.intellij.openapi.project.Project;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.intellij.plugins.testUtil.CopyFile;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.intellij.plugins.relaxNG.RelaxNgTestFixtureKt.relaxNgFixture;

@CopyFile("*.rnc")
@TestApplication
public class RncIndexHighlightingTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private final TestFixture<RelaxNgTestFixture> relaxNg = relaxNgFixture(codeInsightFixture, "highlighting/rnc");

  @Test
  public void testBackwardIncludeRef() {
    relaxNg.get().doHighlightingTest("backward-include-ref.rnc");
  }

  @Test
  public void testInspectionUnusedDefine() {
    relaxNg.get().doHighlightingTest("unused-define.rnc");
  }

  @Test
  public void testInspectionSuppressedUnusedDefine() {
    relaxNg.get().doHighlightingTest("suppressed-unused-define.rnc");
  }

  @Test
  public void testInspectionUsedDefine() {
    relaxNg.get().doHighlightingTest("used-define.rnc");
  }

  @Test
  public void testInclude1() {
    relaxNg.get().getFixture().configureByFiles("include1.rnc", "include1_1.rnc", "include1_2.rnc");
    relaxNg.get().doCustomHighlighting(true, false);
  }
}