// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.plugins.gradle.integrations.maven.codeInsight.actions;

import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtilRt;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.idea.maven.model.MavenId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.Arrays;
import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

/**
 * @author Vladislav.Soroka
 */
@TestApplication
public class AddGradleDslDependencyActionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @BeforeEach
  void setUp() {
    codeInsightFixture.get().setTestDataPath(PlatformTestUtil.getCommunityPath().replace(File.separatorChar, '/') + "/plugins/gradle/java/testData");
  }

  @Test
  public void testAddMavenDependencyInEmptyFile() {
    doTest("testAddMavenDependencyInEmptyFile.gradle", Arrays.asList(new MavenId("testGroupId", "testArtifactId", "1.0")));
  }

  @Test
  public void testAddMavenDependencyIntoExistingBlock() {
    doTest("testAddMavenDependencyIntoExistingBlock.gradle", Arrays.asList(new MavenId("testGroupId", "testArtifactId", "1.0")));
  }

  private void doTest(String file, List<MavenId> ids) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      AddGradleDslDependencyAction.TEST_THREAD_LOCAL.set(ids);
      myFixture.configureByFile(file);
      WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
        myFixture.testAction(new AddGradleDslDependencyAction());
        myFixture.checkResultByFile(FileUtilRt.getNameWithoutExtension(file) + "_after." + FileUtilRt.getExtension(file));
      });
    });
  }
}
