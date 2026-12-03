// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.history.integration;

import com.intellij.history.LocalHistory;
import com.intellij.history.LocalHistoryAction;
import com.intellij.history.core.changes.ChangeSet;
import com.intellij.history.core.tree.Entry;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.history.integration.IntegrationFixture.getContentAsString;
import static com.intellij.history.integration.IntegrationFixture.loadContent;
import static com.intellij.history.integration.IntegrationFixture.setDocumentTextFor;
import static com.intellij.history.integration.IntegrationFixtureKt.integrationFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class ActionsTest {
  private final TestFixture<IntegrationFixture> integrationFixture = integrationFixture();

  @Test
  public void testSavingDocumentBeforeAndAfterAction() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = fixture.createFile("f.txt", "file1");
    loadContent(f);
    fixture.setContent(f, "file2");

    setDocumentTextFor(f, "doc1");

    LocalHistoryAction a = LocalHistory.getInstance().startAction("action");
    setDocumentTextFor(f, "doc2");
    a.finish();

    List<ChangeSet> changes = fixture.getChangesFor(f);
    assertEquals("""
                   action: doc1
                   null: file2
                   null: file1
                   External change: null""", getNameAndOldContent(changes, f));
  }

  /**
   * <strong>This is very important test.</strong>
   * Almost all actions are performed inside surrounding command.
   * Therefore we have to correctly handle such situations.
   */
  @Test
  public void testActionInsideCommand() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    final VirtualFile f = fixture.createFile("f.txt");
    fixture.setContent(f, "initial");
    setDocumentTextFor(f, "doc1");

    EdtTestUtil.runInEdtAndWait(() -> {
      CommandProcessor.getInstance().executeCommand(fixture.getProject(), () -> {
        LocalHistoryAction a = LocalHistory.getInstance().startAction("action");
        setDocumentTextFor(f, "doc2");
        a.finish();
      }, "command", null);
    });

    List<ChangeSet> changes = fixture.getChangesFor(f);
    assertEquals("""
                   command: doc1
                   null: initial
                   null:\s
                   External change: null""", getNameAndOldContent(changes, f));
  }

  @Test
  public void testActionInsideCommandSurroundedWithSomeChanges() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    // see testActionInsideCommand comment
    final VirtualFile f = fixture.createFile("f.txt");

    EdtTestUtil.runInEdtAndWait(() -> {
      CommandProcessor.getInstance().executeCommand(fixture.getProject(), () -> {
        fixture.setContent(f, "file");
        setDocumentTextFor(f, "doc1");

        LocalHistoryAction a = LocalHistory.getInstance().startAction("action");
        setDocumentTextFor(f, "doc2");
        a.finish();

        saveDocument(f);
        fixture.setContent(f, "doc3");
      }, "command", null);
    });

    List<ChangeSet> changes = fixture.getChangesFor(f);
    assertEquals("""
                   command: doc1
                   null:\s
                   External change: null""", getNameAndOldContent(changes, f));
  }

  private @NotNull String getNameAndOldContent(@NotNull List<ChangeSet> changes, @NotNull VirtualFile file) {
    IntegrationFixture fixture = integrationFixture.get();
    return StringUtil.join(changes, change -> {
      String name = change.getName();
      Entry entry = fixture.getEntryFor(change, file);
      String content = entry == null ? "null" : getContentAsString(entry);
      return name + ": " + content;
    }, "\n");
  }

  private static void saveDocument(VirtualFile f) {
    FileDocumentManager dm = FileDocumentManager.getInstance();
    Document document = dm.getDocument(f);
    assertNotNull(document, f.getPath());
    dm.saveDocument(document);
  }
}