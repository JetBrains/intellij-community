// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.xml;

import com.intellij.lang.ASTNode;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileEditorProviderBean;
import com.intellij.openapi.fileEditor.impl.text.PsiAwareTextEditorProvider;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.StressTestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.tools.ide.metrics.benchmark.Benchmark;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.File;
import java.lang.reflect.Method;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@StressTestApplication
public class XmlParsingAdditionalTest {
  private static final Logger LOG = Logger.getInstance(XmlParsingAdditionalTest.class);

  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @BeforeEach
  void setUp() {
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  private static String getTestDataPath() {
    return PlatformTestUtil.getCommunityPath().replace(File.separatorChar, '/') + "/xml/tests/testData/psi/xml";
  }

  private static void transformAllChildren(final ASTNode file) {
    for (ASTNode child = file.getFirstChildNode(); child != null; child = child.getTreeNext()) {
      transformAllChildren(child);
    }
  }

  @Test
  @PerformanceUnitTest
  public void testReparsePerformance(@TestDisposable Disposable disposable, TestInfo testInfo) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    Method testMethod = testInfo.getTestMethod().orElseThrow();
    EdtTestUtil.runInEdtAndWait(() -> {
      FileEditorProviderBean.EP_NAME.getPoint().registerExtension(new FileEditorProviderBean(new PsiAwareTextEditorProvider()),
                                                                  disposable);

      final Project project = myFixture.getProject();

      final PsiFile file = myFixture.configureByFile("performance2.xml");
      assertNotNull(file);
      transformAllChildren(file.getNode());
      final Document doc = myFixture.getDocument(file);
      assertNotNull(doc);

      WriteCommandAction.writeCommandAction(project, file).run(
        () -> Benchmark.newBenchmark("XML reparse using PsiBuilder", () -> {
          for (int i = 0; i < 10; i++) {
            final long start = System.nanoTime();
            doc.insertString(0, "<additional root=\"tag\"/>");
            PsiDocumentManager.getInstance(project).commitDocument(doc);
            LOG.debug("Reparsed for: " + (System.nanoTime() - start));
          }
        }).start(testMethod, "XML reparse using PsiBuilder"));
    });
  }
}
