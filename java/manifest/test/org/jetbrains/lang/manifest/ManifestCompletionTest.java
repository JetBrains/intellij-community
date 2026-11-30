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
package org.jetbrains.lang.manifest;

import com.intellij.codeInsight.completion.LightCompletionTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.codeInsight.completion.LightCompletionTestFixtureKt.lightCompletionTestFixture;
import static com.intellij.codeInsight.completion.LightCompletionTestFixtureKt.lightCompletionTestProjectFixture;

@TestApplication
public class ManifestCompletionTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightCompletionTestProjectFixture();
  private final TestFixture<LightCompletionTestFixture> completion = lightCompletionTestFixture(projectFixture);

  @Test
  public void testHeaderNameCompletionVariants() {
    completion.get().configureFromFileText("MANIFEST.MF", "Specification-V<caret>\n");
    completion.get().complete();
    completion.get().assertContainsItems("Specification-Vendor", "Specification-Version");
    completion.get().assertNotContainItems("Specification-Title");
  }

  @Test
  public void testHeaderNameEnterCompletion() {
    completion.get().configureFromFileText("MANIFEST.MF", "Specification-V<caret>\n");
    completion.get().complete();
    completion.get().assertContainsItems("Specification-Vendor");
    completion.get().selectItem(completion.get().getItems()[0], '\n');
    completion.get().checkResultByText("Specification-Vendor: <caret>\n");
  }

  @Test
  public void testHeaderNameColonCompletion() {
    completion.get().configureFromFileText("MANIFEST.MF", "Specification-V<caret>\n");
    completion.get().complete();
    completion.get().assertContainsItems("Specification-Vendor");
    completion.get().selectItem(completion.get().getItems()[0], ':');
    completion.get().checkResultByText("Specification-Vendor: <caret>\n");
  }

  @Test
  public void testHeaderNameSpaceCompletion() {
    completion.get().configureFromFileText("MANIFEST.MF", "Specification-V<caret>\n");
    completion.get().complete();
    completion.get().assertContainsItems("Specification-Vendor");
    completion.get().selectItem(completion.get().getItems()[0], ' ');
    completion.get().checkResultByText("Specification-Vendor: <caret>\n");
  }
}
