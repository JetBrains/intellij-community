// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.ide.actions;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CustomShortcutSet;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.LoggedErrorProcessor;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ThrowableRunnable;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.swing.JPanel;
import java.util.List;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class BadActionShortcutCheckTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private static final String MARKER = "ShortcutSet of global AnActions should not be changed outside of KeymapManager";

  private final List<String> myLoggedWarnings = ContainerUtil.createConcurrentList();

  private <T extends Throwable> void runTest(@NotNull ThrowableRunnable<T> testRunnable) throws T {
    LoggedErrorProcessor.executeWith(new LoggedErrorProcessor() {
      @Override
      public boolean processWarn(@NotNull String category, @NotNull String message, Throwable t) {
        myLoggedWarnings.add(message);
        return super.processWarn(category, message, t);
      }
    }, testRunnable);
  }

  @AfterEach
  void tearDown() {
    myLoggedWarnings.clear();
  }

  @Test
  public void testActionCanChangeShortcut() {
    runTest(() -> {
      AnAction action1 = new AnAction() {
        @Override
        public void actionPerformed(@NotNull AnActionEvent e) { }
      };
      AnAction action2 = ActionManager.getInstance().getAction(IdeActions.ACTION_DELETE);
      JPanel component = new JPanel();

      action1.registerCustomShortcutSet(action2.getShortcutSet(), component);
      assertWarningShown(false);
    });
  }

  @Test
  public void testGlobalActionCantChangeShortcut1() {
    runTest(() -> {
      AnAction action1 = ActionManager.getInstance().getAction(IdeActions.ACTION_COPY);
      AnAction action2 = ActionManager.getInstance().getAction(IdeActions.ACTION_DELETE);
      JPanel component = new JPanel();

      action1.registerCustomShortcutSet(action2.getShortcutSet(), component);
      assertWarningShown(true);
    });
  }

  @Test
  public void testGlobalActionCantChangeShortcut2() {
    runTest(() -> {
      AnAction action = ActionManager.getInstance().getAction(IdeActions.ACTION_COPY);
      JPanel component = new JPanel();

      action.registerCustomShortcutSet(CustomShortcutSet.EMPTY, component);
      assertWarningShown(true);
    });
  }

  private void assertWarningShown(boolean isExpected) {
    boolean hasWarning = ContainerUtil.exists(myLoggedWarnings, message -> message.contains(MARKER));
    if (hasWarning != isExpected) {
      fail(myLoggedWarnings.toString());
    }
  }
}
