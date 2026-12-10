// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.textmate;

import com.intellij.lang.injection.InjectedLanguageManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.psi.impl.DebugUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import kotlin.Unit;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.util.Set;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.jetbrains.plugins.textmate.TextMateBundlesFixtureKt.TEXTMATE_TEST_DATA_PATH;
import static org.jetbrains.plugins.textmate.TextMateBundlesFixtureKt.textMateBundlesFixture;

/**
 * Checks that a {@code language=} comment injects the language of a TextMate bundle. The comment names the language by a file extension.
 */
@TestApplication
public class TextMateCommentInjectionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<Unit> bundlesFixture = textMateBundlesFixture(Set.of("cpp"));
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(TEXTMATE_TEST_DATA_PATH + "/injection");
  }

  @Test
  public void testCommentInjectionInTextMate() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String testName = PlatformTestUtil.getTestName(testMethodName, false);
    myFixture.configureByFile(testName + ".html");
    String parseTree = ReadAction.computeBlocking(() -> toParseTreeText(myFixture.getFile()));
    PlatformTestUtil.assertSameLinesWithFile(myFixture.getTestDataPath() + "/" + testName + ".txt", parseTree);
  }

  private static @NotNull String toParseTreeText(@NotNull PsiFile file) {
    InjectedLanguageManager manager = InjectedLanguageManager.getInstance(file.getProject());
    return DebugUtil.psiToString(file, true, false, (psiElement, consumer) ->
      manager.enumerate(psiElement, (injectedPsi, _) -> consumer.consume(injectedPsi)));
  }
}
