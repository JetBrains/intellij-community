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
package com.intellij.grazie.spellchecker.inspection;

import com.intellij.codeHighlighting.Pass;
import com.intellij.codeInsight.daemon.impl.DaemonCodeAnalyzerEx;
import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.spellchecker.inspections.CommentSplitter;
import com.intellij.spellchecker.inspections.IdentifierSplitter;
import com.intellij.spellchecker.inspections.PlainTextSplitter;
import com.intellij.spellchecker.inspections.PropertiesSplitter;
import com.intellij.spellchecker.inspections.Splitter;
import com.intellij.spellchecker.inspections.TextSplitter;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl;
import com.intellij.testFramework.junit5.StressTestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.tools.ide.metrics.benchmark.Benchmark;
import com.intellij.util.ArrayUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static com.intellij.grazie.spellchecker.inspection.SpellcheckerInspectionTestFixtureKt.spellcheckerInspectionFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;

@PerformanceUnitTest
@StressTestApplication
public class SpellcheckerPerformanceTest {
  private static final Logger LOG = Logger.getInstance(SpellcheckerPerformanceTest.class);
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<SpellcheckerInspectionTestFixture> spellchecker = spellcheckerInspectionFixture(projectFixture);

  @Test
  public void testLargeTextFileWithManyTypos() {
    CodeInsightTestFixture myFixture = spellchecker.get().getFixture();
    final int typoCount = 5000;
    @SuppressWarnings("SpellCheckingInspection") String text = StringUtil.repeat("aaaaaaaaa ", typoCount);  // about 0.5M

    long start = System.currentTimeMillis();
    VirtualFile file = myFixture.addFileToProject("foo.txt", text).getVirtualFile();
    LOG.debug("creation took " + (System.currentTimeMillis() - start) + " ms");

    start = System.currentTimeMillis();
    myFixture.configureFromExistingVirtualFile(file);
    LOG.debug("configure took " + (System.currentTimeMillis() - start) + " ms");

    start = System.currentTimeMillis();
    runLocalInspections();
    LOG.debug("warm-up took " + (System.currentTimeMillis() - start) + " ms");

    DaemonCodeAnalyzerEx.getInstanceEx(myFixture.getProject()).restart(spellchecker.get().getTestName(false));
    int[] toIgnore = ignoreEverythingExceptInspections();
    Benchmark.newBenchmark("many typos highlighting", () -> {
      assertThat(CodeInsightTestFixtureImpl.instantiateAndRun(myFixture.getFile(), myFixture.getEditor(), toIgnore, false)).hasSize(typoCount);
    }).start();
  }

  @Test
  public void testManyWhitespaces() {
    CodeInsightTestFixture myFixture = spellchecker.get().getFixture();
    final int count = 100000;
    String text = StringUtil.repeat("//\n     \t      \t    \n   \n", count);

    long start = System.currentTimeMillis();
    VirtualFile file = myFixture.addFileToProject("foo.java", text).getVirtualFile();
    LOG.debug("creation took " + (System.currentTimeMillis() - start) + " ms");

    start = System.currentTimeMillis();
    myFixture.configureFromExistingVirtualFile(file);
    LOG.debug("configure took " + (System.currentTimeMillis() - start) + " ms");

    start = System.currentTimeMillis();
    List<HighlightInfo> infos = runLocalInspections();
    assertThat(infos).isEmpty();
    LOG.debug("warm-up took " + (System.currentTimeMillis() - start) + " ms");

    Benchmark.newBenchmark("many whitespaces highlighting", () -> {
      DaemonCodeAnalyzerEx.getInstanceEx(myFixture.getProject()).restart(spellchecker.get().getTestName(false));
      assertThat(runLocalInspections()).isEmpty();
    }).start();
  }

  @Test
  public void testVeryLongEmail() {
    final String text = "\\LONG_EMAIL: " + StringUtil.repeat("ivan.ivanov", 100000) + "@mail.com\n";
    doSplitterPerformanceTest(text, CommentSplitter.getInstance());
  }

  @Test
  public void testVeryLongURL() {
    final String text = "\\LONG_URL:  http://" + StringUtil.repeat("ivan.ivanov", 100000) + ".com\n";
    doSplitterPerformanceTest(text, CommentSplitter.getInstance());
  }

  @Test
  public void testVeryLongHTML() {
    final String text = "\\ LONG_HTML <!--<li>something go here</li>"
                        + StringUtil.repeat("<li>next content</li>", 1000000)
                        + "foooo barrrr <p> text -->";
    doSplitterPerformanceTest(text, CommentSplitter.getInstance());
  }

  @Test
  public void testVeryLongIdentifier() {
    final String text = StringUtil.repeat("identifier1", 1000000);
    doSplitterPerformanceTest(text, IdentifierSplitter.getInstance());
  }

  @Test
  public void testVeryLongSpecialCharacters() {
    final String text = "word" + StringUtil.repeat("\n\t\r\t\n", 1000000);
    doSplitterPerformanceTest(text, TextSplitter.getInstance());
  }

  @Test
  public void testVeryLongProperty() {
    final String text = StringUtil.repeat("properties.test.properties", 1000000);
    doSplitterPerformanceTest(text, PropertiesSplitter.getInstance());
  }

  @Test
  public void testVeryLongList() {
    final String text = StringUtil.repeat("properties,test,properties", 1000000);
    doSplitterPerformanceTest(text, PlainTextSplitter.getInstance());
  }

  private static void doSplitterPerformanceTest(String text, Splitter splitter) {
    Benchmark.newBenchmark("long word for spelling", () -> {
      try {
        splitter.split(text, TextRange.allOf(text), (textRange) -> {});
      }
      catch (ProcessCanceledException pce) {
        System.err.println("pce is thrown");
      }
    }).attempts(1).start();
  }

  @NotNull
  private List<HighlightInfo> runLocalInspections() {
    CodeInsightTestFixture myFixture = spellchecker.get().getFixture();
    myFixture.enableInspections(SpellcheckerInspectionTestFixture.getInspectionTools());
    int[] toIgnore = ignoreEverythingExceptInspections();

    return CodeInsightTestFixtureImpl.instantiateAndRun(myFixture.getFile(), myFixture.getEditor(), toIgnore, false);
  }


  private static int @NotNull [] ignoreEverythingExceptInspections() {
    int[] toIgnore = IntStream.range(0, 2000).toArray();
    int i = ArrayUtil.find(toIgnore, Pass.LOCAL_INSPECTIONS);
    toIgnore[i] = 0; // ignore everything except Pass.LOCAL_INSPECTIONS
    return toIgnore;
  }
}
