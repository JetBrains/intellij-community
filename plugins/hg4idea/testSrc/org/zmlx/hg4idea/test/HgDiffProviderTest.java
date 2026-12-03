/*
 * Copyright 2000-2011 JetBrains s.r.o.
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

import com.intellij.openapi.vcs.changes.ChangeListManagerImpl;
import com.intellij.openapi.vcs.changes.ContentRevision;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;
import org.zmlx.hg4idea.HgRevisionNumber;
import org.zmlx.hg4idea.provider.HgDiffProvider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.zmlx.hg4idea.test.HgFixture.AFILE;
import static org.zmlx.hg4idea.test.HgFixture.AFILE;
import static org.zmlx.hg4idea.test.HgFixture.AFILE;
import static org.zmlx.hg4idea.test.HgFixture.BFILE;
import static org.zmlx.hg4idea.test.HgFixture.BFILE;
import static org.zmlx.hg4idea.test.HgFixture.BFILE;
import static org.zmlx.hg4idea.test.HgFixture.INITIAL_FILE_CONTENT;
import static org.zmlx.hg4idea.test.HgFixture.INITIAL_FILE_CONTENT;
import static org.zmlx.hg4idea.test.HgFixture.INITIAL_FILE_CONTENT;
import static org.zmlx.hg4idea.test.HgFixture.UPDATED_FILE_CONTENT;
import static org.zmlx.hg4idea.test.HgFixture.UPDATED_FILE_CONTENT;
import static org.zmlx.hg4idea.test.HgFixture.UPDATED_FILE_CONTENT;
import static org.zmlx.hg4idea.test.HgFixture.hgSingleUserFixture;

@TestApplication
public class HgDiffProviderTest {
  private final TestFixture<HgFixture> hgFixture = hgSingleUserFixture();

  
  @Test
  public void shouldFindCurrentRevisionForRenamedFile() throws Exception{
    HgFixture fixture = hgFixture.get();
    
    fixture.fillFile(fixture.getProjectDir(), new String[]{ AFILE }, INITIAL_FILE_CONTENT);
    fixture.addAll();
    fixture.commitAll("initial content");
    fixture.fillFile(fixture.getProjectDir(), new String[]{AFILE}, UPDATED_FILE_CONTENT);
    fixture.commitAll("updated content");

    
    fixture.runHgOnProjectRepo("rename", AFILE, BFILE);
    //don't commit 
    
    fixture.refreshVfs();
    ChangeListManagerImpl.getInstanceImpl(fixture.getProject()).ensureUpToDate();
    
    HgDiffProvider diffProvider = new HgDiffProvider(fixture.getProject());

    VirtualFile child = fixture.getWorkingCopyDir().findChild(BFILE);
    ContentRevision fileContent = diffProvider.createFileContent(diffProvider.getCurrentRevision(child), child);

    assertNotNull(fileContent);
    assertEquals(UPDATED_FILE_CONTENT, fileContent.getContent());
  }
  
  @Test
  public void currentRevisionShouldBeTheRevisionInWhichTheFileLastChanged() throws Exception{
    HgFixture fixture = hgFixture.get();
    
    fixture.fillFile(fixture.getProjectDir(), new String[]{AFILE}, INITIAL_FILE_CONTENT);
    fixture.addAll();
    fixture.commitAll("initial content");
    fixture.fillFile(fixture.getProjectDir(), new String[]{AFILE}, UPDATED_FILE_CONTENT);
    fixture.commitAll("updated content");
    
    fixture.fillFile(fixture.getProjectDir(), new String[]{BFILE}, INITIAL_FILE_CONTENT);
    fixture.commitAll("added new file");

    
    
    fixture.refreshVfs();
    HgDiffProvider diffProvider = new HgDiffProvider(fixture.getProject());

    HgRevisionNumber currentRevision = (HgRevisionNumber)diffProvider.getCurrentRevision(fixture.getWorkingCopyDir().findChild(AFILE));
    assertNotNull(currentRevision, "The current revision for AFILE should be found");
    assertEquals("1", currentRevision.getRevision(), "The diff provider should return the revision in which AFILE was last changed");
  }
}
