// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package hg4idea.test.log;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.vcs.log.VcsLogProvider;
import com.intellij.vcs.log.VcsLogUserFilterTest;
import com.intellij.vcs.log.VcsUser;
import com.intellij.vcs.log.util.VcsUserUtil;
import hg4idea.test.HgExecutor;
import hg4idea.test.HgPlatformTestContext;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.zmlx.hg4idea.HgVcs;
import org.zmlx.hg4idea.command.HgWorkingCopyRevisionsCommand;
import org.zmlx.hg4idea.log.HgLogProvider;

import java.io.IOException;
import java.util.Collections;
import java.util.List;

import static com.intellij.openapi.vcs.Executor.append;
import static com.intellij.openapi.vcs.Executor.cd;
import static com.intellij.openapi.vcs.Executor.debug;
import static hg4idea.test.HgExecutor.hg;
import static hg4idea.test.HgPlatformTestContext.hgPlatformContextFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class HgUserFilterTest {
  private final TestFixture<HgPlatformTestContext> hgFixture = hgPlatformContextFixture();
  private VcsLogUserFilterTest myVcsLogUserFilterTest;

  @BeforeEach
  void setUp() throws Exception {
    HgPlatformTestContext context = hgFixture.get();
    cd(context.getProjectRoot());

    myVcsLogUserFilterTest = new VcsLogUserFilterTest(findLogProvider(context.getProject()), context.getProject()) {
      @Override
      @NotNull
      protected String commit(@NotNull VcsUser user) throws IOException {
        boolean success;
        int attempt = 0;
        do {
          success = commitAttempt(user);
        }
        while (!success && attempt++ < 10);
        return new HgWorkingCopyRevisionsCommand(context.getProject()).tip(context.getProjectRoot()).getChangeset();
      }

      private boolean commitAttempt(@NotNull VcsUser user) throws IOException {
        try {
          String file = "file.txt";
          append(file, String.valueOf(Math.random()));
          context.getProjectRoot().refresh(false, true);
          hg("add " + file);
          hg("commit -m ' Commit by " + user.getName() + "' --user '" + VcsUserUtil.toExactString(user) + "'");
          debug(hg("tip"));
        }
        catch (HgExecutor.HgCommandFailedException e) {
          // retry commit in case of "nothing changed" error (hg wrong file status)
          String nothingChangedSubstring = "nothing";
          if (
            StringUtil.containsIgnoreCase(e.getRawError(), nothingChangedSubstring) ||
            StringUtil.containsIgnoreCase(e.getRawOutput(), nothingChangedSubstring)
          ) {
            debug(e.getMessage());
            return false;
          }
          throw e;
        }
        return true;
      }
    };
  }

  @Test
  public void testFullMatching() throws Exception {
    myVcsLogUserFilterTest.testFullMatching();
  }

  @Test
  public void testSynonyms() throws Exception {
    myVcsLogUserFilterTest.testSynonyms(Collections.emptySet());
  }

  @Test
  public void testWeirdCharacters() throws Exception {
    myVcsLogUserFilterTest.testWeirdCharacters();
  }

  @Test
  public void testWeirdNames() throws Exception {
    myVcsLogUserFilterTest.testWeirdNames();
  }

  @Test
  public void testJeka() throws Exception {
    myVcsLogUserFilterTest.testJeka();
  }

  @Test
  public void testTurkishLocale() throws Exception {
    myVcsLogUserFilterTest.testTurkishLocale();
  }

  @Test
  public void testNameAtSurnameEmails() throws Exception {
    myVcsLogUserFilterTest.testNameAtSurnameEmails();
  }

  public static HgLogProvider findLogProvider(@NotNull Project project) {
    List<VcsLogProvider> providers =
      ContainerUtil.filter(VcsLogProvider.LOG_PROVIDER_EP.getExtensions(project),
                           provider -> provider.getSupportedVcs().equals(HgVcs.getKey()));
    assertEquals(1, providers.size(), "Incorrect number of HgLogProviders");
    return (HgLogProvider)providers.get(0);
  }
}
