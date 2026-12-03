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

import com.intellij.execution.process.ProcessOutput;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.vcs.VcsConfiguration;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.zmlx.hg4idea.test.HgFixture.AFILE;
import static org.zmlx.hg4idea.test.HgFixture.BDIR;
import static org.zmlx.hg4idea.test.HgFixture.BFILE;
import static org.zmlx.hg4idea.test.HgFixture.BFILE_PATH;
import static org.zmlx.hg4idea.test.HgFixture.INITIAL_FILE_CONTENT;
import static org.zmlx.hg4idea.test.HgFixture.hgSingleUserFixture;
import static org.zmlx.hg4idea.test.HgTestOutputParser.added;

/**
 * Tests adding files to the Mercurial repository.
 */
@TestApplication
public class HgAddTest {
  private final TestFixture<HgFixture> hgFixture = hgSingleUserFixture();

  protected static final Logger LOG = Logger.getInstance(HgAddTest.class);

  @BeforeEach
  public void before() throws Exception {
    HgFixture fixture = hgFixture.get();
    fixture.doNothingSilently(VcsConfiguration.StandardConfirmation.ADD);
  }

  /**
   * 1. Create a file in the file system.
   * 2. Add the unversioned file to the VCS using the ChangeListManager.
   * 3. Verify that the file was added to the VCS.
   */
  @Test
  public void fileAddedViaChangeListShouldBeAddedToHg() throws Exception {
    HgFixture fixture = hgFixture.get();
    final VirtualFile vf = fixture.createFileInCommand(AFILE, INITIAL_FILE_CONTENT);
    fixture.getChangeListManager().ensureUpToDate();
    fixture.getChangeListManager().addUnversionedFilesToVcs(vf);
    fixture.verifyStatus(added(AFILE));
    fixture.getChangeListManager().checkFilesAreInList(true, vf);
  }

  /**
   * 1. Create a file in the file system.
   * 2. Add the file to the VCS using the native command.
   * 4. Verify that the file is in the default change list.
   */
  @Test
  public void fileAddedViaHgShouldBeAddedInChangeList() throws Exception {
    HgFixture fixture = hgFixture.get();
    final VirtualFile vf = fixture.createFileInCommand(AFILE, INITIAL_FILE_CONTENT);
    ProcessOutput processOutput = fixture.addAll();
    LOG.debug(processOutput.getStdout());
    LOG.debug(processOutput.getStderr());
    fixture.getChangeListManager().checkFilesAreInList(true, vf);
  }

  /**
   * 1. Create some files and directories in the file system.
   * 2. Add them to the VCS via the ChangeListManager.
   * 3. Verify that they are added to the VCS.
   */
  @Test
  public void filesInDirsAddedViaChangeListShouldBeAddedToHg() throws Exception {
    HgFixture fixture = hgFixture.get();
    final VirtualFile afile = fixture.createFileInCommand(AFILE, INITIAL_FILE_CONTENT);
    final VirtualFile bdir = fixture.createDirInCommand(fixture.getWorkingCopyDir(), BDIR);
    final VirtualFile bfile = fixture.createFileInCommand(bdir, BFILE, INITIAL_FILE_CONTENT);
    fixture.getChangeListManager().ensureUpToDate();
    fixture.getChangeListManager().addUnversionedFilesToVcs(afile, bdir, bfile);
    fixture.verifyStatus(added(AFILE), added(BFILE_PATH));
    fixture.getChangeListManager().checkFilesAreInList(true, afile, bfile);
  }

  /**
   * 1. Create some files and directories in the file system.
   * 2. Add them to the VCS natively.
   * 3. Check that they were added to the default change list.
   */
  @Test
  public void filesInDirsAddedViaHgShouldBeAddedInChangeList() throws Exception {
    HgFixture fixture = hgFixture.get();
    final VirtualFile afile = fixture.createFileInCommand(AFILE, INITIAL_FILE_CONTENT);
    final VirtualFile bdir = fixture.createDirInCommand(fixture.getWorkingCopyDir(), BDIR);
    final VirtualFile bfile = fixture.createFileInCommand(bdir, BFILE, INITIAL_FILE_CONTENT);
    ProcessOutput processOutput = fixture.addAll();
    LOG.debug(processOutput.getStdout());
    LOG.debug(processOutput.getStderr());
    fixture.verifyStatus(added(AFILE), added(BFILE_PATH));
    fixture.getChangeListManager().checkFilesAreInList(true, afile, bfile);
  }
}
