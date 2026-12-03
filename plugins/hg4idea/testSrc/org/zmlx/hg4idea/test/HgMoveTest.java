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

import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.zmlx.hg4idea.test.HgFixture.hgSingleUserFixture;

@TestApplication
public class HgMoveTest {
  private final TestFixture<HgFixture> hgFixture = hgSingleUserFixture();

  @Test
  public void testMoveNewFile() throws Exception {
    HgFixture fixture = hgFixture.get();
    VirtualFile parent1 = fixture.createDirInCommand(fixture.getWorkingCopyDir(), "com");
    VirtualFile file = fixture.createFileInCommand(parent1, "a.txt", "new file content");

    VirtualFile parent2 = fixture.createDirInCommand(fixture.getWorkingCopyDir(), "org");
    fixture.moveFileInCommand(file, parent2);
    fixture.getChangeListManager().ensureUpToDate();

    fixture.verifyStatus(HgTestOutputParser.added("org", "a.txt"));
  }

  @Test
  public void testMoveUnchangedFile() throws Exception {
    HgFixture fixture = hgFixture.get();
    VirtualFile parent1 = fixture.createDirInCommand(fixture.getWorkingCopyDir(), "com");
    VirtualFile file = fixture.createFileInCommand(parent1, "a.txt", "new file content");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.runHgOnProjectRepo("commit", "-m", "added file");

    VirtualFile parent2 = fixture.createDirInCommand(fixture.getWorkingCopyDir(), "org");
    fixture.moveFileInCommand(file, parent2);
    fixture.getChangeListManager().ensureUpToDate();

    fixture.verifyStatus(HgTestOutputParser.added("org", "a.txt"), HgTestOutputParser.removed("com", "a.txt"));
  }

  @Test
  public void testMoveFilesUnderFolder() throws Exception {
    HgFixture fixture = hgFixture.get();
    VirtualFile parent1 = fixture.createDirInCommand(fixture.getWorkingCopyDir(), "com");
    VirtualFile dir = fixture.createDirInCommand(parent1, "zzz");
    fixture.createFileInCommand(dir, "a.txt", "new file content");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.runHgOnProjectRepo("commit", "-m", "added file");

    VirtualFile parent2 = fixture.createDirInCommand(fixture.getWorkingCopyDir(), "org");
    fixture.moveFileInCommand(dir, parent2);
    fixture.getChangeListManager().ensureUpToDate();

    fixture.verifyStatus(HgTestOutputParser.added("org", "zzz", "a.txt"), HgTestOutputParser.removed("com", "zzz", "a.txt"));
  }

  @Test
  public void testMoveUnversionedFile() throws Exception {
    HgFixture fixture = hgFixture.get();
    VirtualFile parent1 = fixture.createDirInCommand(fixture.getWorkingCopyDir(), "com");

    Path unversionedFileNio = parent1.toNioPath().resolve("a.txt");
    Files.writeString(unversionedFileNio, "unversioned file content");
    VirtualFile unversionedFile = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(unversionedFileNio);
    fixture.getChangeListManager().ensureUpToDate();

    fixture.verifyStatus(HgTestOutputParser.unknown("com", "a.txt"));

    VirtualFile parent2 = fixture.createDirInCommand(fixture.getWorkingCopyDir(), "org");
    fixture.moveFileInCommand(unversionedFile, parent2);
    fixture.getChangeListManager().ensureUpToDate();

    fixture.verifyStatus(HgTestOutputParser.unknown("org", "a.txt"));
  }

}
