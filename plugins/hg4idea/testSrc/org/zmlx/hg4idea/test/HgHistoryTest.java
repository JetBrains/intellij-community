package org.zmlx.hg4idea.test;

import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.changes.ChangeListManagerImpl;
import com.intellij.openapi.vcs.history.VcsFileRevision;
import com.intellij.openapi.vcs.history.VcsHistorySession;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.vcsUtil.VcsUtil;
import org.junit.jupiter.api.Test;
import org.zmlx.hg4idea.HgVcs;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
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

/**
 * HgHistoryTest tests retrieving file history and specific revisions.
 */
@TestApplication
public class HgHistoryTest {
  private final TestFixture<HgFixture> hgFixture = hgSingleUserFixture();

  /**
   * 1. Make two versions of a file (create, add, commit, modify, commit).
   * 2. Get the revisions history.
   * 3. Verify versions' contents and the current version.
   */
  @Test
  public void testCurrentAndPreviousRevisions() throws Exception {
    HgFixture fixture = hgFixture.get();
    int versions = 0;
    fixture.fillFile(fixture.getProjectDir(), new String[]{ AFILE }, INITIAL_FILE_CONTENT);
    fixture.addAll();
    fixture.commitAll("initial content");
    versions++;
    fixture.fillFile(fixture.getProjectDir(), new String[] { AFILE} , UPDATED_FILE_CONTENT);
    fixture.commitAll("updated content");
    versions++;

    final VcsHistorySession session = getHistorySession(AFILE);
    final List<VcsFileRevision> revisions = session.getRevisionList();
    for (VcsFileRevision rev : revisions) {
      rev.loadContent();
    }

    assertEquals(versions, revisions.size());
    assertTrue(session.isCurrentRevision(revisions.get(0).getRevisionNumber()));
    assertArrayEquals(UPDATED_FILE_CONTENT.getBytes(StandardCharsets.UTF_8), revisions.get(0).loadContent());
    assertArrayEquals(INITIAL_FILE_CONTENT.getBytes(StandardCharsets.UTF_8), revisions.get(1).loadContent());
  }

  /**
   * 1. Make initial version of a file (create, add, commit).
   * 2. Rename file (rename, commit).
   * 3. Update file (modify, commit).
   * 4. Get the file history.
   * 5. Verify revision contents and the current revision.
   */
  @Test
  public void renameShouldPreserveFileHistory() throws Exception {
    HgFixture fixture = hgFixture.get();
    int versions = 0;

    fixture.fillFile(fixture.getProjectDir(), new String[]{ AFILE }, INITIAL_FILE_CONTENT);
    fixture.addAll();
    fixture.commitAll("initial content");
    versions++;

    fixture.runHgOnProjectRepo("rename", AFILE, BFILE);
    fixture.commitAll("file renamed");
    versions++;

    fixture.fillFile(fixture.getProjectDir(), new String[]{ BFILE }, UPDATED_FILE_CONTENT);
    fixture.commitAll("updated content");
    versions++;

    final VcsHistorySession session = getHistorySession(BFILE);
    final List<VcsFileRevision> revisions = session.getRevisionList();
    loadAllRevisions(revisions);

    assertEquals(versions, revisions.size());
    assertTrue(session.isCurrentRevision(revisions.get(0).getRevisionNumber()));
    assertArrayEquals(UPDATED_FILE_CONTENT.getBytes(StandardCharsets.UTF_8), revisions.get(0).loadContent());
    assertArrayEquals(INITIAL_FILE_CONTENT.getBytes(StandardCharsets.UTF_8), revisions.get(2).loadContent());
  }
  
  @Test
  public void locallyRenamedFileShouldGetHistory() throws Exception {
    HgFixture fixture = hgFixture.get();
    int versions = 0;
    fixture.fillFile(fixture.getProjectDir(), new String[]{ AFILE }, INITIAL_FILE_CONTENT);
    fixture.addAll();
    fixture.commitAll("initial content");
    versions++;
    fixture.fillFile(fixture.getProjectDir(), new String[]{AFILE}, UPDATED_FILE_CONTENT);
    fixture.commitAll("updated content");
    versions++;

    
    fixture.runHgOnProjectRepo("rename", AFILE, BFILE);
    //don't commit 

    fixture.refreshVfs();
    ChangeListManagerImpl.getInstanceImpl(fixture.getProject()).ensureUpToDate();
    
    final VcsHistorySession session = getHistorySession(BFILE);
    final List<VcsFileRevision> revisions = session.getRevisionList();
    for (VcsFileRevision rev : revisions) {
      rev.loadContent();
    }

    assertEquals(versions, revisions.size());
    assertTrue(session.isCurrentRevision(revisions.get(0).getRevisionNumber()));
    assertArrayEquals(UPDATED_FILE_CONTENT.getBytes(StandardCharsets.UTF_8), revisions.get(0).loadContent());
    assertArrayEquals(INITIAL_FILE_CONTENT.getBytes(StandardCharsets.UTF_8), revisions.get(1).loadContent());
  }

  private static void loadAllRevisions(Collection<VcsFileRevision> revisions) throws Exception {
    for (VcsFileRevision rev : revisions) {
      rev.loadContent();
    }
  }

  private VcsHistorySession getHistorySession(String relativePath) throws VcsException {
    HgFixture fixture = hgFixture.get();
    return HgVcs.getInstance(fixture.getProject()).getVcsHistoryProvider().createSessionFor(VcsUtil.getFilePath(new File(fixture.getProjectDir(), relativePath), false));
  }

}
