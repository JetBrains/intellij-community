// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.actions;

import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EditorOpenTestUtil;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.TestOnly;

import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;

/**
 * Editor action helpers for the JUnit 5 tests of this package.
 */
@TestOnly
final class EditorActionTestUtil {
  private EditorActionTestUtil() {
  }

  /**
   * Runs the action {@code actionId} in the editor of {@code fixture} in a command on the EDT.
   * Fails when the action is disabled.
   * Then waits for the pending navigation and the editor open.
   * Call it from any thread.
   */
  static void executeAction(@NotNull CodeInsightTestFixture fixture, @NonNls @NotNull String actionId) {
    runInEdtAndWait(() -> {
      Project project = fixture.getProject();
      Editor editor = fixture.getEditor();
      CommandProcessor.getInstance()
        .executeCommand(project, () -> EditorTestUtil.executeAction(editor, actionId, true), "", null, editor.getDocument());
      EditorOpenTestUtil.awaitPendingNavigationAndEditorOpenIfEnabled(project);
    });
  }
}
