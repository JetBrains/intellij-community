// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.history.integration.ui;

import com.intellij.history.integration.IdeaGateway;
import com.intellij.history.integration.IntegrationFixture;
import com.intellij.history.integration.ui.actions.LocalHistoryAction;
import com.intellij.history.integration.ui.actions.ShowHistoryAction;
import com.intellij.history.integration.ui.actions.ShowSelectionHistoryAction;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.VcsDataKeys;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.SkipInHeadlessEnvironment;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.JBIterable;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static com.intellij.history.integration.IntegrationFixture.createChildData;
import static com.intellij.history.integration.IntegrationFixtureKt.integrationFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@SkipInHeadlessEnvironment
public class LocalHistoryActionsTest {
  VirtualFile f;
  Editor editor;
  Document document;

  private final TestFixture<IntegrationFixture> integrationFixture = integrationFixture(newFixture -> {
    f = createChildData(newFixture.getRoot(), "f.txt");

    document = FileDocumentManager.getInstance().getDocument(f);
    document.setText("foo");

    editor = getEditorFactory().createEditor(document, newFixture.getProject());
  });

  @AfterEach
  void releaseEditor() {
    if (editor != null) {
      EdtTestUtil.runInEdtAndWait(() -> getEditorFactory().releaseEditor(editor));
    }
  }

  private static EditorFactory getEditorFactory() {
    return EditorFactory.getInstance();
  }

  @Test
  public void testShowHistoryAction() {
    IntegrationFixture fixture = integrationFixture.get();
    ShowHistoryAction a = new ShowHistoryAction();
    assertStatus(a, fixture.getRoot(), true);
    assertStatus(a, f, true);
    assertStatus(a, null, false);

    assertStatus(a, createChildData(fixture.getRoot(), "f.hprof"), false);
    assertStatus(a, createChildData(fixture.getRoot(), "f.xxx"), false);
  }

  @Test
  public void testLocalHistoryActionDisabledWithoutProject() {
    IntegrationFixture fixture = integrationFixture.get();
    LocalHistoryAction a = new LocalHistoryAction() {
      @Override
      protected void actionPerformed(@NotNull Project p, @NotNull IdeaGateway gw, @NotNull AnActionEvent e) {
      }
    };
    assertStatus(a, fixture.getRoot(), fixture.getProject(), true);
    assertStatus(a, fixture.getRoot(), null, false);
  }

  @Test
  public void testShowSelectionHistoryActionForSelection() {
    IntegrationFixture fixture = integrationFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> editor.getSelectionModel().setSelection(0, 2));

    ShowSelectionHistoryAction a = new ShowSelectionHistoryAction();
    AnActionEvent e = createEventFor(a, new VirtualFile[] {f}, fixture.getProject());
    ReadAction.run(() -> a.update(e));

    assertTrue(e.getPresentation().isEnabled());

    assertEquals("Show History for Selection…", e.getPresentation().getText());
  }

  @Test
  public void testShowSelectionHistoryActionIsDisabledForNonFiles() {
    IntegrationFixture fixture = integrationFixture.get();
    ShowSelectionHistoryAction a = new ShowSelectionHistoryAction();
    assertStatus(a, fixture.getRoot(), false);
    assertStatus(a, null, false);
  }

  @Test
  public void testShowSelectionHistoryActionIsEnabledForEmptySelection() {
    ShowSelectionHistoryAction a = new ShowSelectionHistoryAction();
    assertStatus(a, f, true);
  }

  private void assertStatus(AnAction a, VirtualFile f, boolean isEnabled) {
    IntegrationFixture fixture = integrationFixture.get();
    assertStatus(a, f, fixture.getProject(), isEnabled);
  }

  private void assertStatus(AnAction a, VirtualFile f, Project p, boolean isEnabled) {
    VirtualFile[] files = f == null ? null : new VirtualFile[]{f};
    assertStatus(a, files, p, isEnabled);
  }

  private void assertStatus(AnAction a, VirtualFile[] files, Project p, boolean isEnabled) {
    AnActionEvent e = createEventFor(a, files, p);
    ReadAction.run(() -> a.update(e));
    assertEquals(isEnabled, e.getPresentation().isEnabled());
  }

  private AnActionEvent createEventFor(AnAction a, final VirtualFile[] files, final Project p) {
    DataContext dc = id -> {
      if (VcsDataKeys.VIRTUAL_FILES.is(id)) return JBIterable.of(files);
      if (CommonDataKeys.EDITOR.is(id)) return editor;
      if (CommonDataKeys.PROJECT.is(id)) return p;
      return null;
    };
    return AnActionEvent.createFromAnAction(a, null, "", dc);
  }
}
