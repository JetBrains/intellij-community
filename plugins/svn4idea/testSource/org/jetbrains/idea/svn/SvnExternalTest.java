// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.svn;

import com.intellij.openapi.vcs.FileStatus;
import com.intellij.openapi.vcs.VcsConfiguration;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileSystem;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.idea.svn.api.Url;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;
import java.util.concurrent.TimeoutException;

import static com.intellij.util.containers.ContainerUtil.ar;
import static com.intellij.util.containers.ContainerUtil.map;
import static org.hamcrest.CoreMatchers.equalTo;
import static org.hamcrest.CoreMatchers.hasItem;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.jetbrains.idea.svn.SvnFixture.svnFixture;
import static org.jetbrains.idea.svn.SvnUtil.parseUrl;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class SvnExternalTest {
  private final TestFixture<SvnFixture> svnFixture = svnFixture();

  private Url myMainUrl;
  private Url myExternalURL;

  @BeforeEach
  public void before() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE);
    myMainUrl = fixture.getRepositoryUrl().appendPath("root/source", false);
    myExternalURL = fixture.getRepositoryUrl().appendPath("root/target", false);
  }

  @Test
  public void testExternalCopyIsDetected() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.prepareExternal();
    assertWorkingCopies();
  }

  @Test
  public void testExternalCopyIsDetectedAnotherRepo() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.prepareExternal(true, true, true);
    assertWorkingCopies();
  }

  private void assertWorkingCopies() {
    SvnFixture fixture = svnFixture.get();
    List<RootUrlInfo> infos = fixture.getVcs().getSvnFileUrlMapping().getAllWcInfos();
    Url[] urls = ar(fixture.getAnotherRepoUrl() != null ? parseUrl(fixture.getAnotherRepoUrl() + "/root/target", false) : myExternalURL, myMainUrl);

    assertThat(map(infos, RootUrlInfo::getUrl), containsInAnyOrder(urls));
  }

  @Test
  public void testInnerCopyDetected() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.prepareInnerCopy(false);

    assertWorkingCopies();
    assertThat(map(fixture.getVcs().getSvnFileUrlMapping().getAllWcInfos(), RootUrlInfo::getType), hasItem(equalTo(NestedCopyType.inner)));
  }

  @Test
  public void testSimpleExternalsStatus() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.prepareExternal();
    simpleExternalStatusImpl();
  }

  @Test
  public void testSimpleExternalsAnotherStatus() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.prepareExternal(true, true, true);
    simpleExternalStatusImpl();
  }

  private void simpleExternalStatusImpl() {
    SvnFixture fixture = svnFixture.get();
    final File sourceFile = new File(fixture.getWorkingCopyDir().getPath(), "source" + File.separator + "s1.txt");
    final File externalFile = new File(fixture.getWorkingCopyDir().getPath(), "source" + File.separator + "external" + File.separator + "t12.txt");
    final VirtualFileSystem lfs = StandardFileSystems.local();
    final VirtualFile vf1 = lfs.refreshAndFindFileByPath(sourceFile.getAbsolutePath());
    final VirtualFile vf2 = lfs.refreshAndFindFileByPath(externalFile.getAbsolutePath());

    assertNotNull(vf1);
    assertNotNull(vf2);

    fixture.editFileInCommand(vf1, "test externals 123" + System.currentTimeMillis());
    fixture.editFileInCommand(vf2, "test externals 123" + System.currentTimeMillis());
    fixture.refreshChanges();

    final Change change1 = fixture.getChangeListManager().getChange(vf1);
    final Change change2 = fixture.getChangeListManager().getChange(vf2);

    assertNotNull(change1);
    assertNotNull(change2);
    assertNotNull(change1.getBeforeRevision());
    assertNotNull(change2.getBeforeRevision());
    assertNotNull(change1.getAfterRevision());
    assertNotNull(change2.getAfterRevision());
  }

  @Test
  public void testUpdatedCreatedExternalFromIDEA() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.prepareExternal(false, false, false);
    updatedCreatedExternalFromIDEAImpl();
  }

  @Test
  public void testUpdatedCreatedExternalFromIDEAAnother() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.prepareExternal(false, false, true);
    updatedCreatedExternalFromIDEAImpl();
  }

  private void updatedCreatedExternalFromIDEAImpl() {
    SvnFixture fixture = svnFixture.get();
    fixture.imitUpdate();

    final File sourceDir = new File(fixture.getWorkingCopyDir().getPath(), "source");
    final File externalFile = new File(sourceDir, "external/t11.txt");
    final VirtualFile externalVf = StandardFileSystems.local().refreshAndFindFileByPath(externalFile.getAbsolutePath());
    assertNotNull(externalVf);
  }

  @Test
  public void testUncommittedExternalStatus() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.prepareExternal(false, true, false);
    uncommittedExternalStatusImpl();
  }

  @Test
  public void testUncommittedExternalStatusAnother() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.prepareExternal(false, true, true);
    uncommittedExternalStatusImpl();
  }

  private void uncommittedExternalStatusImpl() {
    SvnFixture fixture = svnFixture.get();
    final File sourceDir = new File(fixture.getWorkingCopyDir().getPath(), "source");
    final File externalFile = new File(sourceDir, "external/t11.txt");
    final VirtualFile externalVf = StandardFileSystems.local().refreshAndFindFileByPath(externalFile.getAbsolutePath());
    assertNotNull(externalVf);
    fixture.editFileInCommand(externalVf, "some new content");
    fixture.refreshChanges();

    final Change change = fixture.getChangeListManager().getChange(externalVf);
    assertNotNull(change);
    assertEquals(FileStatus.MODIFIED, change.getFileStatus());
  }

  @Test
  public void testUncommittedExternalCopyIsDetected() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.prepareExternal(false, false, false);
    uncommittedExternalCopyIsDetectedImpl();
  }

  @Test
  public void testUncommittedExternalCopyIsDetectedAnother() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.prepareExternal(false, false, true);
    uncommittedExternalCopyIsDetectedImpl();
  }

  private void uncommittedExternalCopyIsDetectedImpl() throws TimeoutException {
    SvnFixture fixture = svnFixture.get();
    fixture.imitUpdate();
    fixture.refreshSvnMappingsSynchronously();

    assertWorkingCopies();
  }
}
