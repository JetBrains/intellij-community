// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vcs.ui.CommitMessage;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.vcs.log.VcsUser;
import com.intellij.vcs.log.VcsUserRegistry;
import com.intellij.vcs.log.util.VcsUserUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class CoAuthoredCompletionContributorTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @Test
  public void testCoAuthored() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    configure("Test\n\nCo-<caret>");
    myFixture.completeBasic();
    myFixture.checkResult("""
                            Test

                            Co-authored-by:\s""");
  }

  @Test
  public void testSignedOff() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    configure("Test\n\nSig<caret>");
    myFixture.completeBasic();
    myFixture.checkResult("""
                            Test

                            Signed-off-by:\s""");
  }

  @Test
  public void testNoCoAuthoredAtStart() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    configure("Co-<caret>");
    assertEquals(0, myFixture.completeBasic().length);
  }

  @Test
  public void testNoCoAuthoredAtLineMiddle() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    configure("Test\n\nHello Co-<caret>");
    assertEquals(0, myFixture.completeBasic().length);
  }

  @Test
  public void testAuthors() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    ServiceContainerUtil.registerOrReplaceServiceInstance(myFixture.getProject(),
                                                          VcsUserRegistry.class,
                                                          new MockVcsUserRegistry(),
                                                          myFixture.getTestRootDisposable());
    configure("Test\n\nCo-authored-by: x<caret>");
    myFixture.completeBasic();
    myFixture.assertPreferredCompletionItems(0, "xyz <xyz@example.com>", "xyz2 <xyz2@example.com>");
  }

  private void configure(String text) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.txt", text);
    var commitMessage = new CommitMessage(myFixture.getProject());
    Disposer.register(myFixture.getTestRootDisposable(), commitMessage);
    myFixture.getEditor().getDocument().putUserData(CommitMessage.DATA_KEY, commitMessage);
  }

  private static class MockVcsUserRegistry implements VcsUserRegistry {
    @Override
    public @NotNull Set<VcsUser> getUsers() {
      return Set.of(createUser("xyz", "xyz@example.com"),
                    createUser("xyz2", "xyz2@example.com"),
                    createUser("abc", "abc@example.com"));
    }

    @Override
    public @NotNull VcsUser createUser(@NotNull String name, @NotNull String email) {
      return VcsUserUtil.createUser(name, email);
    }
  }
}
