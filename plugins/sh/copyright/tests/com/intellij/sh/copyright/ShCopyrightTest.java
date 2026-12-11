// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.sh.copyright;

import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.maddyhome.idea.copyright.CopyrightProfile;
import com.maddyhome.idea.copyright.psi.UpdateCopyright;
import com.maddyhome.idea.copyright.psi.UpdateCopyrightFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@TestApplication
public class ShCopyrightTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  private static String getTestDataPath() {
    return PluginPathManager.getPluginHomePath("sh") + "/copyright/testData/copyright/";
  }

  @Test
  public void testEmpty() throws Exception { doTest(); }
  @Test
  public void testWithShebang() throws Exception { doTest(); }
  @Test
  public void testWithoutShebang() throws Exception { doTest(); }
  @Test
  public void testEmptyWithCopyright() throws Exception { doTest(); }
  @Test
  public void testWithShebangWithComment() throws Exception { doTest(); }
  @Test
  public void testWithShebangWithLinefeed() throws Exception { doTest(); }
  @Test
  public void testWithShebangEditedCopyright() throws Exception { doTest(); }
  @Test
  public void testWithoutShebangWithLinefeed() throws Exception { doTest(); }
  @Test
  public void testWithoutShebangEditedCopyright() throws Exception { doTest(); }

  private void doTest() throws Exception {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String testName = PlatformTestUtil.getTestName(testMethodName, true);
    myFixture.configureByFile(testName + ".sh");

    CopyrightProfile profile = new CopyrightProfile();
    profile.setNotice("Copyright notice\nOver multiple lines");
    UpdateCopyright updateCopyright = ReadAction.computeBlocking(() -> {
      UpdateCopyright update = UpdateCopyrightFactory.createUpdateCopyright(myFixture.getProject(), myFixture.getModule(), myFixture.getFile(), profile);
      update.prepare();
      return update;
    });
    updateCopyright.complete();

    myFixture.checkResultByFile(testName + ".after.sh");
  }
}
