package org.zmlx.hg4idea.test;

import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;
import org.zmlx.hg4idea.HgRevisionNumber;
import org.zmlx.hg4idea.command.HgCatCommand;
import org.zmlx.hg4idea.command.HgRevertCommand;
import org.zmlx.hg4idea.execution.HgCommandResult;

import java.io.File;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.zmlx.hg4idea.test.HgFixture.hgSingleUserFixture;

@TestApplication
public class HgRevertTest {
  private final TestFixture<HgFixture> hgFixture = hgSingleUserFixture();

  @Test
  public void testRevertToCurrentRevision() throws Exception {
    HgFixture fixture = hgFixture.get();
    fixture.fillFile(fixture.getProjectDir(), new String[]{"file.txt"}, "initial contents");
    fixture.runHgOnProjectRepo("add", ".");
    fixture.runHgOnProjectRepo("commit", "-m", "initial contents");

    fixture.fillFile(fixture.getProjectDir(), new String[]{"file.txt"}, "new contents");

    HgRevertCommand revertCommand = new HgRevertCommand(fixture.getProject());
    revertCommand.execute(fixture.getRepo().getDir(), Collections.singleton(new File(fixture.getProjectDir(), "file.txt").getPath()), null, false);

    HgCatCommand catCommand = new HgCatCommand(fixture.getProject());
    HgCommandResult result = catCommand.execute(fixture.getHgFile("file.txt"), null, Charset.defaultCharset());
    assertNotNull(result);
    assertEquals("initial contents",
                 new String(result.getBytesOutput(), StandardCharsets.UTF_8), "Wrong cat output: " + result.getRawOutput() + "with error:" + result.getRawError());
  }


  @Test
  public void testRevertToGivenRevision() throws Exception {
    HgFixture fixture = hgFixture.get();
    fixture.fillFile(fixture.getProjectDir(), new String[]{"file.txt"}, "initial contents");
    fixture.runHgOnProjectRepo("add", ".");
    fixture.runHgOnProjectRepo("commit", "-m", "initial contents");

    fixture.fillFile(fixture.getProjectDir(), new String[]{"file.txt"}, "new contents");
    fixture.runHgOnProjectRepo("commit", "-m", "new contents");

    HgRevertCommand revertCommand = new HgRevertCommand(fixture.getProject());
    revertCommand.execute(fixture.getRepo().getDir(), Collections.singleton(new File(fixture.getProjectDir(), "file.txt").getPath()),
                          HgRevisionNumber.getLocalInstance("0"), false);

    HgCatCommand catCommand = new HgCatCommand(fixture.getProject());
    HgCommandResult result = catCommand.execute(fixture.getHgFile("file.txt"), HgRevisionNumber.getLocalInstance("0"), Charset.defaultCharset());
    assertNotNull(result);
    assertEquals("initial contents",
                 new String(result.getBytesOutput(), StandardCharsets.UTF_8), "Wrong cat output: " + result.getRawOutput() + "with error:" + result.getRawError());
  }
}
