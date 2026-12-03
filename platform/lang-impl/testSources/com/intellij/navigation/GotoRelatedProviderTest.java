// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.navigation;

import com.intellij.ide.actions.GotoRelatedSymbolAction;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.ExtensionTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import javax.swing.JLabel;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightModuleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class GotoRelatedProviderTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightModuleFixture(projectFixture);

  @Test
  public void testGetItemsMustBeCalledOutsideEDT(@TestDisposable Disposable disposable) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    ExtensionPointName<GotoRelatedProvider> name = new ExtensionPointName<>("com.intellij.gotoRelatedProvider");
    ExtensionTestUtil.addExtensions(name, List.of(new MyGotoRelatedProvider()), disposable);
    myFixture.configureByText("test.txt", "xxx");
    EdtTestUtil.runInEdtAndWait(() -> {
      Document document = myFixture.getEditor().getDocument();
      GotoRelatedSymbolAction action = new GotoRelatedSymbolAction();
      for (int i=0; i<document.getTextLength(); i++) {
        UIUtil.dispatchAllInvocationEvents();
        countPsiElement.set(0);
        countDataContext.set(0);
        myFixture.getEditor().getCaretModel().moveToOffset(i);
        DataContext context = SimpleDataContext.builder()
          .add(CommonDataKeys.PROJECT, myFixture.getProject())
          .add(CommonDataKeys.PSI_FILE, myFixture.getFile())
          .add(CommonDataKeys.EDITOR, myFixture.getEditor())
          .add(CommonDataKeys.PSI_ELEMENT, myFixture.getFile().findElementAt(myFixture.getEditor().getCaretModel().getOffset()))
          .add(PlatformCoreDataKeys.CONTEXT_COMPONENT, new JLabel())
          .build();
        action.actionPerformed(AnActionEvent.createFromAnAction(action, null, "", context));
        assertTrue(countPsiElement.get() != 0);
        assertTrue(countDataContext.get() != 0);
      }
    });
  }

  private static final AtomicInteger countPsiElement = new AtomicInteger();
  private static final AtomicInteger countDataContext = new AtomicInteger();
  static class MyGotoRelatedProvider extends GotoRelatedProvider {
    @Override
    public @NotNull List<? extends GotoRelatedItem> getItems(@NotNull PsiElement psiElement) {
      countPsiElement.incrementAndGet();
      ThreadingAssertions.assertBackgroundThread();
      return List.of();
    }

    @Override
    public @NotNull List<? extends GotoRelatedItem> getItems(@NotNull DataContext context) {
      countDataContext.incrementAndGet();
      ThreadingAssertions.assertBackgroundThread();
      return List.of();
    }
  }
}
