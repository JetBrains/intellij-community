// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionGroup;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.actionSystem.impl.ActionManagerImpl;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.actionSystem.impl.Utils;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.platform.ide.customization.ExternalProductResourceUrls;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Iterator;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.assertj.core.api.Assertions.assertThat;

@TestApplication
public class ActionsWithBrokenUpdateMethodTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  @BeforeEach
  void stubProductUrls(@TestDisposable Disposable disposable) {
    ServiceContainerUtil.replaceService(ApplicationManager.getApplication(), ExternalProductResourceUrls.class,
                                        new ExternalProductResourceUrls() { }, disposable);
  }

  @Test
  public void testActionsUpdateMethods() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ActionManagerImpl actionManager = (ActionManagerImpl)ActionManager.getInstance();

      AnActionEvent event1 = new AnActionEvent(null, DataContext.EMPTY_CONTEXT,
                                               ActionPlaces.UNKNOWN, new Presentation(), actionManager, 0);
      AnActionEvent event2 = new AnActionEvent(null, SimpleDataContext.getProjectContext(projectFixture.get()),
                                               ActionPlaces.UNKNOWN, new Presentation(), actionManager, 0);
      Utils.initUpdateSession(event1);
      Utils.initUpdateSession(event2);

      ArrayList<String> failed = new ArrayList<>();
      for (Iterator<AnAction> iterator = actionManager.actions(false).iterator(); iterator.hasNext(); ) {
        AnAction action = iterator.next();
        // check invalid getRequiredData usages
        try {
          action.update(event1);
          action.update(event2);

          if (action instanceof ActionGroup group) {
            group.getChildren(null);
            group.getChildren(event1);
            group.getChildren(event2);
          }
        }
        catch (Throwable e) {
          e.printStackTrace();
          failed.add(String.format("%s (%s): %s", actionManager.getId(action), action.getClass().getName(), e.getMessage()));
        }
      }

      assertThat(failed).as("The following actions threw an error with empty DataContext: ").isEmpty();
    });
  }
}
