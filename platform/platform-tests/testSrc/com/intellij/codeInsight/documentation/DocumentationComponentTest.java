// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.codeInsight.documentation;

import com.intellij.codeInsight.CodeInsightBundle;
import com.intellij.codeInsight.CodeInsightSettings;
import com.intellij.openapi.actionSystem.ActionGroup;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.ToggleAction;
import com.intellij.openapi.actionSystem.impl.ActionButton;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ObjectUtils;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class DocumentationComponentTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  @Test
  public void testShowPopupAutomaticallyAction(@TestDisposable Disposable disposable) {
    runInEdtAndWait(() -> doTestShowPopupAutomaticallyAction(disposable));
  }

  private void doTestShowPopupAutomaticallyAction(Disposable disposable) {
    DocumentationComponent component = createDocumentationComponent(disposable);
    String actionText = CodeInsightBundle.message("javadoc.show.popup.automatically");
    ToggleAction showPopupAction = ObjectUtils.tryCast(findAction(component, actionText), ToggleAction.class);
    assertNotNull(showPopupAction);
    CodeInsightSettings settings = CodeInsightSettings.getInstance();
    boolean info = settings.AUTO_POPUP_JAVADOC_INFO;
    try {
      AnActionEvent event = createEvent();
      assertEquals(info, showPopupAction.isSelected(event));
      showPopupAction.setSelected(event, true);
      assertTrue(showPopupAction.isSelected(event));
      assertTrue(settings.AUTO_POPUP_JAVADOC_INFO);
      showPopupAction.setSelected(event, false);
      assertFalse(settings.AUTO_POPUP_JAVADOC_INFO);
      assertFalse(showPopupAction.isSelected(event));
    }
    finally {
      settings.AUTO_POPUP_JAVADOC_INFO = info;
    }
  }

  private static @NotNull DocumentationComponent createDocumentationComponent(Disposable disposable) {
    DocumentationManager manager = DocumentationManager.getInstance(projectFixture.get());
    DocumentationComponent component = new DocumentationComponent(manager);
    Disposer.register(disposable, component);
    return component;
  }

  private static @NotNull AnActionEvent createEvent() {
    DataContext context = SimpleDataContext.builder()
      .add(CommonDataKeys.PROJECT, projectFixture.get())
      .build();
    return AnActionEvent.createFromDataContext("", null, context);
  }

  private static @Nullable AnAction findAction(DocumentationComponent component, String actionText) {
    ActionButton gearIcon = UIUtil.findComponentOfType(component, ActionButton.class);
    assertNotNull(gearIcon);
    AnAction group = gearIcon.getAction();
    assertTrue(group instanceof ActionGroup);
    AnAction[] children = ((ActionGroup)group).getChildren(createEvent());
    return ContainerUtil.find(children, action -> action.getTemplateText().equals(actionText));
  }
}
