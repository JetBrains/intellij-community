/*
 * Copyright 2000-2017 JetBrains s.r.o.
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
package com.intellij.java.psi.codeStyle.autodetect;

import com.intellij.openapi.editor.Document;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.LightProjectDescriptor;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.StressTestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.tools.ide.metrics.benchmark.Benchmark;
import org.junit.jupiter.api.Test;

import static com.intellij.psi.autodetect.IndentAutoDetectionTestUtil.detectIndentOptions;
import static com.intellij.psi.codeStyle.CommonCodeStyleSettings.IndentOptions;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@PerformanceUnitTest
@StressTestApplication
public class JavaAutoDetectIndentPerformanceTest {
  private static final String FILE_NAME = "bigFile.java";

  private static final TestFixture<LightJavaProject> projectFixture =
    lightJavaProjectFixture(LightProjectDescriptor.EMPTY_PROJECT_DESCRIPTOR);
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture =
    lightJavaCodeInsightFixture(projectFixture, "/java/java-tests/testData/psi/autodetect/");

  @Test
  public void testBigColdFile() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    fixture.configureByFile(FILE_NAME);

    VirtualFile file = fixture.getFile().getVirtualFile();
    Document document = fixture.getEditor().getDocument();
    IndentOptions options = detectIndentOptions(fixture.getProject(), file, document);
    assertEquals(2, options.INDENT_SIZE, "Detect indent mismatch");
  }
  
  @Test
  public void testBigHotFile() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    fixture.configureByFile(FILE_NAME);
    VirtualFile file = fixture.getFile().getVirtualFile();
    Document document = fixture.getEditor().getDocument();
    detectIndentOptions(fixture.getProject(), file, document);

    Benchmark
      .newBenchmark("Detecting indent on hot file", () -> detectIndentOptions(fixture.getProject(), file, document))
      .start();
  }
  
  @Test
  public void testBigOneLineFile() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    fixture.configureByFile("oneLine.json");
    VirtualFile file = fixture.getFile().getVirtualFile();
    Document document = fixture.getEditor().getDocument();
    detectIndentOptions(fixture.getProject(), file, document);
  }
}