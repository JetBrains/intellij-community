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
package com.intellij.lang.properties;

import com.intellij.codeInsight.EnterActionTestUtil;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.tools.ide.metrics.benchmark.Benchmark;
import org.jetbrains.annotations.NonNls;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@TestApplication
public class PropertiesEnterTest {
  @NonNls private static final String BASE_PATH = "/propertiesFile/enter/";

  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false);
    codeInsightFixture.get().setTestDataPath(PluginPathManager.getPluginHomePath("properties") + "/tests/testData");
  }

  private void typeEnter() {
    EnterActionTestUtil.performAction(codeInsightFixture.get());
  }

  @Test
  public void testEndLine() { doTest(); }
  @Test
  public void testComment() { doTest(); }
  @Test
  public void testKey() { doTest(); }
  @Test
  public void testValue() { doTest(); }
  @Test
  public void testBackslash() { doTest(); }
  @Test
  public void testBeforeComment() { doTest(); }

  @Test
  @PerformanceUnitTest
  public void testPerformance() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String line = "some.relatively.long.property.name=And here's some property value for that really unique key, nice to have\n";
    String text = StringUtil.repeat(line, 20000) + "<caret>\n" + StringUtil.repeat(line, 10000);
    myFixture.configureByText("performance.properties", text);
    Benchmark.newBenchmark("Property files editing", () -> EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.type("aaaa=bbb");
      PsiDocumentManager.getInstance(myFixture.getProject()).commitAllDocuments();
    })).runAsStressTest().start();
  }

  private void doTest() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(BASE_PATH + testName + ".properties");
    typeEnter();
    myFixture.checkResultByFile(BASE_PATH + testName + "_after.properties");
  }
}
