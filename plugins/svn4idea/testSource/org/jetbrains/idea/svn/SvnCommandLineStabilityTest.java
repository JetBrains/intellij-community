// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.idea.svn;

import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.idea.svn.api.Target;
import org.jetbrains.idea.svn.auth.AuthenticationService;
import org.jetbrains.idea.svn.commandLine.Command;
import org.jetbrains.idea.svn.commandLine.CommandExecutor;
import org.jetbrains.idea.svn.commandLine.CommandRuntime;
import org.jetbrains.idea.svn.commandLine.SvnBindException;
import org.jetbrains.idea.svn.commandLine.SvnCommandName;
import org.junit.jupiter.api.Test;

import java.io.File;

import static com.intellij.openapi.vfs.VfsUtilCore.virtualToIoFile;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.isEmptyString;
import static org.jetbrains.idea.svn.SvnFixture.svnFixture;

@TestApplication
public class SvnCommandLineStabilityTest {
  private final TestFixture<SvnFixture> svnFixture = svnFixture();

  @Test
  public void no_error_on_many_info_calls() throws Exception {
    for (int i = 0; i < 200; i++) {
      assertThat(runInfo().getOutput(), not(isEmptyString()));
    }
  }

  @NotNull
  private CommandExecutor runInfo() throws SvnBindException {
    SvnFixture fixture = svnFixture.get();
    File workingDirectory = virtualToIoFile(fixture.getWorkingCopyDir());
    Command command = new Command(SvnCommandName.info);

    command.setTarget(Target.on(workingDirectory));
    command.setWorkingDirectory(workingDirectory);
    command.put("--xml");

    CommandRuntime runtime = new CommandRuntime(fixture.getVcs(), new AuthenticationService(fixture.getVcs(), true));
    return runtime.runWithAuthenticationAttempt(command);
  }
}
