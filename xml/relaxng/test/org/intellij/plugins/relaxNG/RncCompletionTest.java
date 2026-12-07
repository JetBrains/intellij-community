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

import com.intellij.codeInsight.completion.impl.CamelHumpMatcher;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.intellij.plugins.testUtil.CopyFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.intellij.plugins.relaxNG.RelaxNgTestFixtureKt.relaxNgFixture;

@TestApplication
public class RncCompletionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private final TestFixture<RelaxNgTestFixture> relaxNg = relaxNgFixture(codeInsightFixture, "completion/rnc");

  @BeforeEach
  void setUp(@TestDisposable Disposable disposable) {
    CamelHumpMatcher.forceStartMatching(disposable);
  }

  @Test
  public void testCompleteKeyword1() {
    relaxNg.get().doTestCompletion("complete-keyword-1", "rnc");
  }

  @Test
  public void testCompleteKeyword2() {
    relaxNg.get().doTestCompletion("complete-keyword-2", "rnc");
  }

  @Test
  public void testCompleteRef1() {
    relaxNg.get().doTestCompletion("complete-ref-1", "rnc");
  }

  @Test
  public void testCompleteRef2() {
    relaxNg.get().doTestCompletion("complete-ref-2", "rnc");
  }

  @CopyFile("included.rnc")
  @Test
  public void testCompleteRef3() {
    relaxNg.get().doTestCompletion("complete-ref-3", "rnc");
  }

  @Test
  public void testCompleteRef4() {
    relaxNg.get().doTestCompletion("complete-ref-4", "rnc");
  }
}