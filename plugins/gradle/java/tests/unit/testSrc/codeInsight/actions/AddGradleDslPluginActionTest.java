/*
 * Copyright 2000-2013 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jetbrains.plugins.gradle.codeInsight.actions;

import com.intellij.gradle.java.groovy.codeInsight.actions.AddGradleDslPluginAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtilRt;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.common.BazelTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

/**
 * @author Vladislav.Soroka
 */
@TestApplication
public class AddGradleDslPluginActionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @BeforeEach
  void setUp() {
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  @Test
  public void testApplyPlugin() {
    doTest("testApplyPlugin.gradle", "java");
  }

  @Test
  public void testApplyPluginInsideClosure() {
    codeInsightFixture.get().configureByFile("testApplyPluginInsideClosure.gradle");
    doTest("testApplyPluginInsideClosure.gradle", "java");
  }

  private void doTest(String file, String pluginName) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      AddGradleDslPluginAction.TEST_THREAD_LOCAL.set(pluginName);
      myFixture.configureByFile(file);
      WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
        myFixture.testAction(new AddGradleDslPluginAction());
        myFixture.checkResultByFile(FileUtilRt.getNameWithoutExtension(file) + "_after." + FileUtilRt.getExtension(file));
      });
    });
  }

  private static String getTestDataPath() {
    if (BazelTestUtil.isUnderBazelTest()) {
      return BazelTestUtil.getFileFromBazelRuntime("@community//plugins/gradle:testData").toAbsolutePath().toString();
    }
    return PlatformTestUtil.getCommunityPath().replace(File.separatorChar, '/') + "/plugins/gradle/testData";
  }
}
