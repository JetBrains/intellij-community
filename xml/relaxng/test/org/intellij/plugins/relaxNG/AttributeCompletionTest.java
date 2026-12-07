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

@CopyFile("*.rng")
@TestApplication
public class AttributeCompletionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private final TestFixture<RelaxNgTestFixture> relaxNg = relaxNgFixture(codeInsightFixture, "completion");

  @Test
  public void testAttributeCompletion1() {
    relaxNg.get().doTestCompletion("attribute-completion-1.xml", new String[]{ "foo" });
  }

  @Test
  public void testAttributeCompletion2() {
    relaxNg.get().doTestCompletion("attribute-completion-2.xml", new String[]{ "1.0" });
  }

  @Test
  public void testAttributeCompletion3() {
    relaxNg.get().doTestCompletion("attribute-completion-3.xml", "1.0", "2.0");
  }

  @Test
  public void testAttributeCompletion4() {
    relaxNg.get().doTestCompletion("attribute-completion-4.xml", "1.0", "2.0");
  }

  @Test
  public void testAttributeCompletion5() {
    relaxNg.get().doTestCompletion("attribute-completion-5.xml", "foo", "bar");
  }

  @Test
  public void testAttributeCompletion6() {
    relaxNg.get().doTestCompletion("attribute-completion-6.xml", "p:foo", "p:bar");
  }

  @Test
  public void testAttrCombine() {
    relaxNg.get().doTestCompletion("attr-combine.xml", "foo", "bar");
  }
}