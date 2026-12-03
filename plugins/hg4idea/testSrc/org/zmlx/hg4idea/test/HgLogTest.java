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

import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;
import org.zmlx.hg4idea.HgFileRevision;
import org.zmlx.hg4idea.command.HgLogCommand;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.zmlx.hg4idea.test.HgFixture.hgSingleUserFixture;

@TestApplication
public class HgLogTest {
  private final TestFixture<HgFixture> hgFixture = hgSingleUserFixture();

  
  @Test
  public void testCommitMessagesWithMultipleLines() throws Exception {
    HgFixture fixture = hgFixture.get();
    fixture.fillFile(fixture.getProjectDir(), new String[]{"file.txt"}, "initial contents");
    fixture.runHgOnProjectRepo("add", ".");
    fixture.runHgOnProjectRepo("commit", "-m", "initial\ncontents");

    fixture.fillFile(fixture.getProjectDir(), new String[]{"file.txt"}, "updated contents");
    fixture.runHgOnProjectRepo("commit", "-m", "updated\ncontents");

    List<HgFileRevision> fileLog = new HgLogCommand(fixture.getProject()).execute(fixture.getHgFile("file.txt"), 10, false);
    assertEquals(2, fileLog.size(), "The file history should show two entries");
  }
}
