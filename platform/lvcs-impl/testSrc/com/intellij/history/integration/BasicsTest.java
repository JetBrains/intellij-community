// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.history.integration;

import com.intellij.history.LocalHistory;
import com.intellij.history.core.changes.ChangeSet;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.vfs.JarFileSystem;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ExceptionUtil;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static com.intellij.history.integration.IntegrationFixture.createChildData;
import static com.intellij.history.integration.IntegrationFixture.getContentAsString;
import static com.intellij.history.integration.IntegrationFixture.setDocumentTextFor;
import static com.intellij.history.integration.IntegrationFixtureKt.integrationFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class BasicsTest {
  private final TestFixture<IntegrationFixture> integrationFixture = integrationFixture();

  @Test
  public void testProcessingCommands() {
    IntegrationFixture fixture = integrationFixture.get();
    final VirtualFile[] f = new VirtualFile[1];

    EdtTestUtil.runInEdtAndWait(() -> {
      ApplicationManager.getApplication().runWriteAction(() -> CommandProcessor.getInstance().executeCommand(fixture.getProject(), () -> {
        try {
          f[0] = createChildData(fixture.getRoot(), "f1.txt");
          f[0].setBinaryContent(new byte[]{1});
          f[0].setBinaryContent(new byte[]{2});
        }
        catch (IOException e) {
          ExceptionUtil.rethrow(e);
        }
      }, "name", null));
    });

    assertThat(fixture.getChangesFor(f[0])).hasSize(1);
  }

  @Test
  public void testPuttingUserLabel() {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = createChildData(fixture.getRoot(), "f.txt");

    LocalHistory.getInstance().putUserLabel(fixture.getProject(), "global");

    assertEquals(2, fixture.getChangesFor(f).size());
    assertThat(fixture.getChangesFor(fixture.getRoot())).hasSize(3);

    LocalHistory.getInstance().putUserLabel(fixture.getProject(), "file");

    List<ChangeSet> changes = fixture.getChangesFor(f);
    assertEquals(3, changes.size());
    assertEquals("file", changes.get(0).getLabel());
    assertEquals(-1, changes.get(0).getLabelColor());
    assertEquals("global", changes.get(1).getLabel());
    assertEquals(-1, changes.get(1).getLabelColor());
  }

  @Test
  public void testPuttingSystemLabel() {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = createChildData(fixture.getRoot(), "file.txt");

    assertEquals(1, fixture.getChangesFor(f).size());
    assertEquals(2, fixture.getChangesFor(fixture.getRoot()).size());

    LocalHistory.getInstance().putSystemLabel(fixture.getProject(), "label");

    List<ChangeSet> changes = fixture.getChangesFor(f);
    assertEquals(2, changes.size());
    assertEquals("label", changes.get(0).getLabel());

    changes = fixture.getChangesFor(fixture.getRoot());
    assertEquals(3, changes.size());
    assertEquals("label", changes.get(0).getLabel());
  }

  @Test
  public void testPuttingLabelWithUnsavedDocuments() {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = createChildData(fixture.getRoot(), "f.txt");
    fixture.setContent(f, "1");

    setDocumentTextFor(f, "2");
    LocalHistory.getInstance().putSystemLabel(fixture.getProject(), "label");

    setDocumentTextFor(f, "3");
    LocalHistory.getInstance().putUserLabel(fixture.getProject(), "label");

    setDocumentTextFor(f, "4");
    LocalHistory.getInstance().putUserLabel(fixture.getProject(), "label");

    List<ChangeSet> rr = fixture.getChangesFor(f);
    assertEquals(8, rr.size()); // 5 changes + 3 labels
    assertEquals("4", getContentAsString(fixture.getCurrentEntry(f)));
    assertEquals("4", getContentAsString(fixture.getEntryFor(rr.get(0), f)));
    assertEquals("3", getContentAsString(fixture.getEntryFor(rr.get(1), f)));
    assertEquals("3", getContentAsString(fixture.getEntryFor(rr.get(2), f)));
    assertEquals("2", getContentAsString(fixture.getEntryFor(rr.get(3), f)));
    assertEquals("2", getContentAsString(fixture.getEntryFor(rr.get(4), f)));
    assertEquals("1", getContentAsString(fixture.getEntryFor(rr.get(5), f)));
    assertEquals("", getContentAsString(fixture.getEntryFor(rr.get(6), f)));
  }

  @Test
  public void testDoNotRegisterSameUnsavedDocumentContentTwice() {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = createChildData(fixture.getRoot(), "f.txt");
    fixture.setContent(f, "1");

    setDocumentTextFor(f, "2");
    LocalHistory.getInstance().putSystemLabel(fixture.getProject(), "label");
    LocalHistory.getInstance().putUserLabel(fixture.getProject(), "label");

    List<ChangeSet> rr = fixture.getChangesFor(f);
    assertEquals(5, rr.size()); // 3 changes + 2 labels
    assertEquals("2", getContentAsString(fixture.getCurrentEntry(f)));
    assertEquals("2", getContentAsString(fixture.getEntryFor(rr.get(0), f)));
    assertEquals("2", getContentAsString(fixture.getEntryFor(rr.get(1), f)));
    assertEquals("1", getContentAsString(fixture.getEntryFor(rr.get(2), f)));
    assertEquals("", getContentAsString(fixture.getEntryFor(rr.get(3), f)));
  }

  @Test
  public void testIsUnderControl() {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f1 = createChildData(fixture.getRoot(), "file.txt");
    VirtualFile f2 = createChildData(fixture.getRoot(), "file." + FileListeningTest.IGNORED_EXTENSION);

    assertTrue(LocalHistory.getInstance().isUnderControl(f1));
    assertFalse(LocalHistory.getInstance().isUnderControl(f2));
  }

  @Test
  public void testDoNotRegisterChangesNotInLocalFS() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    File f = new File(fixture.getRoot().getPath(), "f.jar");
    WriteAction.runAndWait(() -> {
      try (JarOutputStream jar = new JarOutputStream(new FileOutputStream(f))) {

        jar.putNextEntry(new JarEntry("file.txt"));
        jar.write(1);
        jar.closeEntry();
      }
    });

    VirtualFile vfile = StandardFileSystems.local().refreshAndFindFileByPath(f.getAbsolutePath());
    assertNotNull(vfile);

    VirtualFile jarRoot = JarFileSystem.getInstance().getJarRootForLocalFile(vfile);
    assertEquals(1, jarRoot.findChild("file.txt").contentsToByteArray()[0]);

    assertThat(fixture.getChangesFor(fixture.getRoot())).hasSize(2);

    WriteAction.runAndWait(() -> {
      try (JarOutputStream jar = new JarOutputStream(new FileOutputStream(f))) {
        JarEntry e = new JarEntry("file.txt");
        e.setTime(f.lastModified() + 10000);
        jar.putNextEntry(e);
        jar.write(2);
        jar.closeEntry();
      }
      f.setLastModified(f.lastModified() + 10000);
    });


    LocalFileSystem.getInstance().refreshWithoutFileWatcher(false);
    JarFileSystem.getInstance().refreshWithoutFileWatcher(false);
    jarRoot = JarFileSystem.getInstance().getJarRootForLocalFile(vfile);
    assertThat((int)jarRoot.findChild("file.txt").contentsToByteArray()[0]).isEqualTo(2);

    assertThat(fixture.getChangesFor(fixture.getRoot())).hasSize(2);
    assertThat(fixture.getChangesFor(jarRoot)).hasSize(2);
  }
}
