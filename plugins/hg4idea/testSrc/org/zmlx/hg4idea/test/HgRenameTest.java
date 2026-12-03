// Copyright 2008-2010 Victor Iacoban
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
// http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software distributed under
// the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND,
// either express or implied. See the License for the specific language governing permissions and
// limitations under the License.
package org.zmlx.hg4idea.test;

import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.io.File;

import static com.intellij.openapi.vcs.Executor.overwrite;
import static org.zmlx.hg4idea.test.HgFixture.hgSingleUserFixture;

@TestApplication
public class HgRenameTest {
  private final TestFixture<HgFixture> hgFixture = hgSingleUserFixture();

  @Test
  public void testRenameUnmodifiedFile() throws Exception {
    HgFixture fixture = hgFixture.get();
    VirtualFile file = fixture.createFileInCommand("a.txt", "new file content");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.runHgOnProjectRepo("commit", "-m", "added file");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.renameFileInCommand(file, "b.txt");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.verifyStatus(HgTestOutputParser.added("b.txt"), HgTestOutputParser.removed("a.txt"));
  }

  @Test
  public void testRenameModifiedFile() throws Exception {
    HgFixture fixture = hgFixture.get();
    VirtualFile file = fixture.createFileInCommand("a.txt", "new file content");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.runHgOnProjectRepo("commit", "-m", "added file");
    fixture.getChangeListManager().ensureUpToDate();
    overwrite(VfsUtilCore.virtualToIoFile(file), "modified new file content");
    fixture.verifyStatus(HgTestOutputParser.modified("a.txt"));
    fixture.renameFileInCommand(file, "b.txt");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.verifyStatus(HgTestOutputParser.added("b.txt"), HgTestOutputParser.removed("a.txt"));
  }

  @Test
  public void testRenameNewFile() throws Exception {
    HgFixture fixture = hgFixture.get();
    VirtualFile file = fixture.createFileInCommand("a.txt", "new file content");
    fixture.renameFileInCommand(file, "b.txt");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.verifyStatus(HgTestOutputParser.added("b.txt"));
  }

  @Test
  public void testRenameRenamedFile() throws Exception {
    HgFixture fixture = hgFixture.get();
    VirtualFile file = fixture.createFileInCommand("a.txt", "new file content");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.runHgOnProjectRepo("commit", "-m", "added file");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.renameFileInCommand(file, "b.txt");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.renameFileInCommand(file, "c.txt");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.verifyStatus(HgTestOutputParser.added("c.txt"), HgTestOutputParser.removed("a.txt"));
  }

  @Test
  public void testRenameVersionedFolder() throws Exception {
    HgFixture fixture = hgFixture.get();
    VirtualFile parent = fixture.createDirInCommand(fixture.getWorkingCopyDir(), "com");
    fixture.createFileInCommand(parent, "a.txt", "new file content");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.runHgOnProjectRepo("commit", "-m", "added file");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.renameFileInCommand(parent, "org");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.verifyStatus(HgTestOutputParser.added("org", "a.txt"), HgTestOutputParser.removed("com", "a.txt"));
  }

  @Test
  public void testRenameUnversionedFolder() throws Exception {
    HgFixture fixture = hgFixture.get();
    VirtualFile parent = fixture.createDirInCommand(fixture.getWorkingCopyDir(), "com");

    File unversionedFile = new File(parent.getPath(), "a.txt");
    fixture.makeFile(unversionedFile);
    fixture.getChangeListManager().ensureUpToDate();
    fixture.verifyStatus(HgTestOutputParser.unknown("com", "a.txt"));
    fixture.renameFileInCommand(parent, "org");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.verifyStatus(HgTestOutputParser.unknown("org", "a.txt"));
  }

  @Test
  public void testRenameUnversionedFile() throws Exception {
    HgFixture fixture = hgFixture.get();
    File unversionedFile = new File(fixture.getWorkingCopyDir().getPath(), "a.txt");
    VirtualFile file = fixture.makeFile(unversionedFile);
    fixture.getChangeListManager().ensureUpToDate();
    fixture.verifyStatus(HgTestOutputParser.unknown("a.txt"));
    fixture.renameFileInCommand(file, "b.txt");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.verifyStatus(HgTestOutputParser.unknown("b.txt"));
  }
}
