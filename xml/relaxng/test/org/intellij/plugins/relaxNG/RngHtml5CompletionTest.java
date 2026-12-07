/*
 * Copyright 2000-2010 JetBrains s.r.o.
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
package org.intellij.plugins.relaxNG;

import com.intellij.openapi.project.Project;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.intellij.plugins.relaxNG.RelaxNgTestFixtureKt.relaxNgFixture;

@TestApplication
public class RngHtml5CompletionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private final TestFixture<RelaxNgTestFixture> relaxNg = relaxNgFixture(codeInsightFixture, "completion");

  @Test
  public void testHtml5_1() {
    relaxNg.get().getFixture().testCompletionTyping("html5_1.xml", "\n", "html5_1_after.xml");
  }

  @Test
  public void testHtml5_2() {
    relaxNg.get().doTestCompletion("html5_2");
  }

  @Test
  public void testHtml5_3() {
    relaxNg.get().doTestCompletion("html5_3");
  }

  @Test
  public void testHtml5_4() {
    relaxNg.get().doTestCompletion("html5_4");
  }

  @Test
  public void testHtml5_5() {
    relaxNg.get().doTestCompletion("html5_5");
  }

  @Test
  public void testHtml5_6() {
    relaxNg.get().doTestCompletion("html5_6");
  }

  @Test
  public void testHtml5_7() {
    relaxNg.get().doTestCompletion("html5_7");
  }

  @Test
  public void testHtml5_8() {
    relaxNg.get().doTestCompletion("html5_8");
  }

  @Test
  public void testHtml5_9() {
    relaxNg.get().doTestCompletion("html5_9");
  }

  @Test
  public void testHtml5_10() {
    relaxNg.get().doTestCompletion("html5_10");
  }

  @Test
  public void testHtml5_11() {
    relaxNg.get().getFixture().testCompletionTyping("/html5_11.xml", "\n", "/html5_11_after.xml");
  }

  @Test
  public void testHtml5_12() {
    relaxNg.get().doTestCompletion("html5_12");
  }

  @Test
  public void testHtml5_13() {
    relaxNg.get().getFixture().testCompletionTyping("/html5_13.xml", "\n", "/html5_13_after.xml");
  }

  @Test
  public void testHtml5_14() {
    relaxNg.get().doTestCompletion("html5_14");
  }

  @Test
  public void testHtml5_15() {
    relaxNg.get().getFixture().testCompletionTyping("/html5_15.xml", "\n", "/html5_15_after.xml");
  }

  @Test
  public void testHtml5_16() {
    relaxNg.get().getFixture().testCompletionTyping("html5_16.xml", "\n", "html5_16_after.xml");
  }

  @Test
  public void testHtml5_overwritten_attributes() {
    relaxNg.get().getFixture().testCompletionTyping("html5_overwritten_attributes.xml", "a\n", "html5_overwritten_attributes_after.xml");
  }
}
