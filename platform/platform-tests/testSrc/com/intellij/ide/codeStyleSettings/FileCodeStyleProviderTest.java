// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.ide.codeStyleSettings;

import com.intellij.application.options.CodeStyle;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.psi.codeStyle.CodeStyleSettings;
import com.intellij.psi.codeStyle.FileCodeStyleProvider;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class FileCodeStyleProviderTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  private CodeStyleSettings myTestSettings;

  @BeforeEach
  void setUp(@TestDisposable Disposable disposable) {
    myTestSettings =  CodeStyle.createTestSettings();

    FileCodeStyleProvider.EP_NAME.getPoint().registerExtension(new TestCodeStyleProvider(), disposable);
  }

  private class TestCodeStyleProvider implements FileCodeStyleProvider {
    static final AtomicInteger counter = new AtomicInteger();
    @Override
    public CodeStyleSettings getSettings(@NotNull PsiFile file) {
      counter.incrementAndGet();
      return myTestSettings;
    }
  }


  @Test
  public void testFileCodeStyleProvider() {
    PsiFile psiFile = codeInsightFixture.get().configureByText("a.java", "class Foo {}");
    CodeStyle.dropTemporarySettings(psiFile.getProject());
    CodeStyleSettings settings = CodeStyle.getSettings(psiFile);
    assertSame(myTestSettings, settings);
  }

  @Test
  public void testCodeStyleSettingsDoNotRecomputedOnEachDocumentChangedBecauseItsCrazyExpensive() {
    PsiFile psiFile = codeInsightFixture.get().configureByText("a.java", "class Foo {}");
    CodeStyle.dropTemporarySettings(psiFile.getProject());
    CodeStyleSettings settings = CodeStyle.getSettings(psiFile);
    assertSame(myTestSettings, settings);
    assertTrue(TestCodeStyleProvider.counter.get()>0);
    // Off the EDT, the cache sends its "computed" notification to the EDT later. Let it run before the settings change.
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue());
    Document document = psiFile.getFileDocument();
    myTestSettings.getModificationTracker().incModificationCount();

    TestCodeStyleProvider.counter.set(0);
    for (int i=0; i<10; i++) {
      myTestSettings.getModificationTracker().incModificationCount();
      WriteCommandAction.runWriteCommandAction(psiFile.getProject(), () -> document.insertString(0, "xxx"));
      assertEquals(0, TestCodeStyleProvider.counter.get());
    }
    myTestSettings.getModificationTracker().incModificationCount();
    CodeStyleSettings settings2 = CodeStyle.getSettings(psiFile);
    assertSame(myTestSettings, settings2);
    assertTrue(TestCodeStyleProvider.counter.get()>0);
  }
}
