/*
 * Copyright 2000-2010 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.zmlx.hg4idea.test;

import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;
import org.zmlx.hg4idea.command.HgPushCommand;

import java.io.File;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.zmlx.hg4idea.test.HgFixture.AFILE;
import static org.zmlx.hg4idea.test.HgFixture.AFILE;
import static org.zmlx.hg4idea.test.HgFixture.AFILE;
import static org.zmlx.hg4idea.test.HgFixture.hgCollaborativeFixture;

/**
 * @author Kirill Likhodedov
 */
@TestApplication
public class HgPushTest {
  private final TestFixture<HgFixture> hgFixture = hgCollaborativeFixture();

  /**
   * Tests 'push' using only native commands.
   * This is to test the harness.
   */
  @Test
  public void testNativeCommands() throws Exception {
    HgFixture fixture = hgFixture.get();
    fixture.createFileInCommand(AFILE, "initial content");
    fixture.addAll();
    fixture.commitAll("add");
    fixture.runHgOnProjectRepo("push");

    updateParentRepo();
    assertNotNull(fixture.getParentRepo().getDir().findChild(AFILE));
  }

  /**
   * Testing HgPushCommand:
   * 1. Create a file, add to the VCS and commit via ChangeListManager.
   * 2. Push via HgPushCommand.
   * 3. Natively update parent repository.
   * 4. Verify that the changes appeared there.
   */
  @Test
  public void testHgPushCommand() throws Exception {
    HgFixture fixture = hgFixture.get();
    final VirtualFile vf = fixture.createFileInCommand(AFILE, "initial content");
    fixture.getChangeListManager().addUnversionedFilesToVcs(vf);
    fixture.getChangeListManager().checkFilesAreInList(true, vf);
    fixture.getChangeListManager().commitFiles(vf);

    new HgPushCommand(fixture.getProject(), fixture.getRepo().getDir(), fixture.getParentRepo().getDir().getPath()).executeInCurrentThread();

    updateParentRepo();
    assertNotNull(fixture.getParentRepo().getDir().findChild(AFILE));
  }

  private void updateParentRepo() throws IOException {
    HgFixture fixture = hgFixture.get();
    VirtualFile parentRepoDir = fixture.getParentRepo().getDir();
    fixture.runHg(new File(parentRepoDir.getPath()), "update");
    parentRepoDir.refresh(false, true);
  }
}
