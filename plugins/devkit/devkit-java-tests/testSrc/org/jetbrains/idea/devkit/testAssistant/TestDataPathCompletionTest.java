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
package org.jetbrains.idea.devkit.testAssistant;

import com.intellij.openapi.application.PathManager;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.idea.devkit.DevkitJavaTestsUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.BeforeEach;

import static org.jetbrains.idea.devkit.testAssistant.TestDataPathFixtureKt.testDataPathFixture;


@TestDataPath("$CONTENT_ROOT/testData/completeTestDataPath")
@TestApplication
public class TestDataPathCompletionTest {
  private final TestFixture<TestDataPathFixture> testData =
    testDataPathFixture(PathManager.getHomePath() + DevkitJavaTestsUtil.TESTDATA_PATH + "completeTestDataPath");

  private String testName;

  @BeforeEach
  void setUpTestName(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false);
  }

  @Test
  public void testProjectRoot() {
    doTest();
  }

  @Test
  public void testReferencesAfterProjectRoot() {
    doTest();
  }

  @Test
  public void testContentRoot() {
    doTest();
  }

  @Test
  public void testReferencesAfterContentRoot() {
    doTest();
  }

  private void doTest() {
    JavaCodeInsightTestFixture myFixture = testData.get().getFixture();
    myFixture.configureByFile(testName + ".java");
    myFixture.completeBasic();
    myFixture.checkResultByFile(testName + "_after.java");
  }

}
