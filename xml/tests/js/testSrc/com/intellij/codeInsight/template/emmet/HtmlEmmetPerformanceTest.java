// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.template.emmet;

import com.google.common.base.Joiner;
import com.intellij.codeInsight.XmlTestUtil;
import com.intellij.ide.DataManager;
import com.intellij.ide.highlighter.HtmlFileType;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.editor.actionSystem.EditorAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.StressTestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.tools.ide.metrics.benchmark.Benchmark;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.File;
import java.nio.charset.StandardCharsets;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@PerformanceUnitTest
@StressTestApplication
public class HtmlEmmetPerformanceTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @BeforeEach
  void setUp() {
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  @Test
  public void testPerformance(TestInfo testInfo) throws Exception {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String fileContent = FileUtil.loadFile(new File(getTestDataPath() + "/performance.html"), StandardCharsets.UTF_8);
    String testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true);
    Benchmark.newBenchmark(testName, () -> {
      EdtTestUtil.runInEdtAndWait(() -> {
        for (int i = 0; i < 50; i++) {
          myFixture.configureByText(HtmlFileType.INSTANCE, fileContent);
          PsiDocumentManager.getInstance(myFixture.getProject()).commitDocument(myFixture.getDocument(myFixture.getFile()));
          EditorAction action = (EditorAction)ActionManager.getInstance().getAction(IdeActions.ACTION_EXPAND_LIVE_TEMPLATE_BY_TAB);
          //noinspection deprecation
          action.actionPerformed(myFixture.getEditor(), DataManager.getInstance().getDataContext());
          NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
          PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        }
      });
    }).start();
    myFixture.checkResultByFile("performance_after.html");
  }

  private static @NotNull String getTestDataPath() {
    return Joiner.on(File.separatorChar).join(XmlTestUtil.getXmlTestDataPath(), "codeInsight", "template", "emmet", "performance");
  }
}
