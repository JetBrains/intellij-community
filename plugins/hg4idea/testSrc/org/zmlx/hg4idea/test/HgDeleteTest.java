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

import com.intellij.openapi.vcs.VcsConfiguration;
import com.intellij.openapi.vcs.VcsTestUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.File;

import static com.intellij.openapi.vcs.Executor.overwrite;
import static org.junit.jupiter.api.Assertions.fail;
import static org.zmlx.hg4idea.test.HgFixture.hgSingleUserFixture;

@TestApplication
public class HgDeleteTest {
  private final TestFixture<HgFixture> hgFixture = hgSingleUserFixture();

  @Test
  public void testDeleteUnmodifiedFile() throws Exception {
    HgFixture fixture = hgFixture.get();
    VirtualFile file = fixture.createFileInCommand("a.txt", "new file content");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.runHgOnProjectRepo("commit", "-m", "added file");
    fixture.deleteFileInCommand(file);
    fixture.getChangeListManager().ensureUpToDate();
    fixture.verifyStatus(HgTestOutputParser.removed("a.txt"));
  }

  @Test
  public void testDeleteUnversionedFile() throws Exception {
    HgFixture fixture = hgFixture.get();
    VirtualFile file = fixture.makeFile(new File(fixture.getWorkingCopyDir().getPath(), "a.txt"));
    fixture.verifyStatus(HgTestOutputParser.unknown("a.txt"));
    fixture.deleteFileInCommand(file);
    Assertions.assertFalse(file.exists());
  }

  @Test
  public void testDeleteNewFile() {
    HgFixture fixture = hgFixture.get();
    VirtualFile file = fixture.createFileInCommand("a.txt", "new file content");
    fixture.deleteFileInCommand(file);
    Assertions.assertFalse(file.exists());
  }

  @Test
  public void testDeleteModifiedFile() throws Exception {
    HgFixture fixture = hgFixture.get();
    VirtualFile file = fixture.createFileInCommand("a.txt", "new file content");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.runHgOnProjectRepo("commit", "-m", "added file");
    overwrite(VfsUtilCore.virtualToIoFile(file), "even newer content");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.verifyStatus(HgTestOutputParser.modified("a.txt"));
    fixture.deleteFileInCommand(file);
    fixture.getChangeListManager().ensureUpToDate();
    fixture.verifyStatus(HgTestOutputParser.removed("a.txt"));
  }

  @Test
  public void testDeleteDirWithFiles() throws Exception {
    HgFixture fixture = hgFixture.get();
    VirtualFile parent = fixture.createDirInCommand(fixture.getWorkingCopyDir(), "com");
    fixture.createFileInCommand(parent, "a.txt", "new file content");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.runHgOnProjectRepo("commit", "-m", "added file");
    fixture.deleteFileInCommand(parent);
    fixture.getChangeListManager().ensureUpToDate();
    fixture.verifyStatus(HgTestOutputParser.removed("com", "a.txt"));
  }

  /**
   * When deleting a file which was newly added to repository, this file shouldn't be prompted for removal from the repository.
   * 1. Create a file and add it to the repository.
   * 2. Remove the file from disk.
   * 3. File shouldn't be prompted for removal from repository.
   */
  @Test
  public void testNewlyAddedFileShouldNotBePromptedForRemoval() {
    HgFixture fixture = hgFixture.get();
    fixture.showConfirmation(VcsConfiguration.StandardConfirmation.REMOVE);
    final VirtualFile vf = fixture.createFileInCommand("a.txt", null);
    fixture.getChangeListManager().ensureUpToDate();
    final HgMockVcsHelper helper = fixture.registerMockVcsHelper();
    helper.addListener(new VcsHelperListener() {
      @Override
      public void dialogInvoked() {
        fail("No dialog should be invoked, because newly added file should be silently removed from the repository");
      }
    });
    fixture.deleteFileInCommand(vf);
  }

  /**
   * A file is also considered to be newly added, if it has a history, but the last action was removal of that file.
   * 1. Create a file, add it to the repository and commit.
   * 2. Delete the file and commit it.
   * 3. Create the file again and add it to the repository.
   * 4. Delete the file.
   * 5. File shouldn't be prompted for removal from repository.
   */
  @Test
  public void testJustDeletedAndThenAddedFileShouldNotBePromptedForRemoval() {
    HgFixture fixture = hgFixture.get();
    VirtualFile vf = fixture.createFileInCommand("a.txt", null);
    fixture.getChangeListManager().ensureUpToDate();
    fixture.getChangeListManager().commitFiles(vf);
    fixture.deleteFileInCommand(vf);
    fixture.getChangeListManager().ensureUpToDate();
    fixture.getChangeListManager().commitFiles(vf);

    fixture.showConfirmation(VcsConfiguration.StandardConfirmation.REMOVE);
    vf = fixture.createFileInCommand("a.txt", null);
    fixture.getChangeListManager().ensureUpToDate();
    final HgMockVcsHelper helper = fixture.registerMockVcsHelper();
    helper.addListener(new VcsHelperListener() {
      @Override
      public void dialogInvoked() {
        fail("No dialog should be invoked, because newly added file should be silently removed from the repository");
      }
    });
    VcsTestUtil.deleteFileInCommand(fixture.getProject(), vf);
  }

}
