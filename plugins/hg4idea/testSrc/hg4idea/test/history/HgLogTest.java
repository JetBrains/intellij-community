package hg4idea.test.history;

import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import hg4idea.test.HgPlatformTestContext;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.zmlx.hg4idea.HgFile;
import org.zmlx.hg4idea.HgFileRevision;
import org.zmlx.hg4idea.command.HgLogCommand;
import org.zmlx.hg4idea.execution.HgCommandException;

import java.util.List;

import static com.intellij.openapi.vcs.Executor.cd;
import static com.intellij.openapi.vcs.Executor.touch;
import static hg4idea.test.HgExecutor.hg;
import static hg4idea.test.HgPlatformTestContext.hgPlatformContextFixture;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class HgLogTest {
  private final TestFixture<HgPlatformTestContext> hgFixture = hgPlatformContextFixture();

  @Test
  public void testParseCopiedWithoutBraces() throws HgCommandException {
    parseCopied("f.txt");
  }

  @Test
  public void testParseCopiedWithBraces() throws HgCommandException {
    parseCopied("(f.txt)");
  }

  private void parseCopied(@NotNull String sourceFileName) throws HgCommandException {
    HgPlatformTestContext context = hgFixture.get();
    cd(context.getRepository());
    String copiedFileName = "copy".concat(sourceFileName);
    touch(sourceFileName);
    context.getRepository().refresh(false, true);
    hg("add " + sourceFileName);
    hg("commit -m a ");
    hg("cp " + sourceFileName + " " + copiedFileName);
    context.getRepository().refresh(false, true);
    hg("commit -m a ");
    HgLogCommand logCommand = new HgLogCommand(context.getProject());
    logCommand.setFollowCopies(false);
    VirtualFile copiedFile = context.getRepository().findChild(copiedFileName);
    assert copiedFile != null;
    final HgFile hgFile = new HgFile(context.getRepository(), VfsUtilCore.virtualToIoFile(copiedFile));
    List<HgFileRevision> revisions = logCommand.execute(hgFile, 1, true);
    HgFileRevision rev = revisions.get(0);
    assertTrue(!rev.getAddedFiles().isEmpty());
  }
}
