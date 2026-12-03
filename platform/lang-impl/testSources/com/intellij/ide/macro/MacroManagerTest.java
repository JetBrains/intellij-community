// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.ide.macro;

import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.io.File;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class MacroManagerTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  private void doTest(String filePath, String str, String expected) throws Macro.ExecutionCancelledException {
    PsiFile file = codeInsightFixture.get().addFileToProject(filePath, "");
    DataContext context = getContext(file.getVirtualFile());
    String actual = ReadAction.computeBlocking(() -> MacroManager.getInstance().expandMacrosInString(str, false, context));
    assertEquals(expected, actual);
  }

  public DataContext getContext(VirtualFile file) {
    Project project = codeInsightFixture.get().getProject();
    return SimpleDataContext.builder()
      .add(CommonDataKeys.PROJECT, project)
      .add(CommonDataKeys.VIRTUAL_FILE, file)
      .add(PlatformCoreDataKeys.PROJECT_FILE_DIRECTORY, PlatformTestUtil.getOrCreateProjectBaseDir(project))
      .build();
  }

  @Test
  public void testFileParentDirMacro() throws Throwable {
    doTest(
      "foo/bar/baz/test.txt",
      "ans: $FileParentDir(bar)$ ",
      "ans: " + codeInsightFixture.get().getTempDirPath() + File.separator + "foo "
    );
    doTest(
      "foo/bar/baz/test2.txt",
      "ans: $FileDirPathFromParent(bar)$ ",
      "ans: baz" + File.separator + " "
    );
    doTest(
      "foo/bar/baz/test3.txt",
      "ans: $FileDirPathFromParent(foo/bar)$ ",
      "ans: baz" + File.separator + " "
    );
    doTest(
      "foo/bar/baz/test4.txt",
      "ans: $FileDirPathFromParent(foo/bar/baz/)$ ",
      "ans:  "
    );
  }

  @Test
  public void testFileDirPathFromParentMacro_NoParentFound() throws Throwable {
    PsiFile file = codeInsightFixture.get().addFileToProject("foo/bar/baz/test.txt", "");
    String args = "ans: $FileDirPathFromParent(qqq/)$ ";
    DataContext context = getContext(file.getVirtualFile());
    String actual = ReadAction.computeBlocking(() -> MacroManager.getInstance().expandMacrosInString(args, false, context));
    String expected = "ans: " + FileUtil.toSystemDependentName(StringUtil.trimEnd(file.getVirtualFile().getParent().getPath(), "/") + "/ ");
    assertEquals(expected, actual);
  }

  @Test
  public void testContentRootMacro() throws Exception {
    String root = FileUtil.toSystemDependentName(ModuleRootManager.getInstance(codeInsightFixture.get().getModule()).getContentRoots()[0].getPath());
    doTest("foo/bar/baz.txt", "$ContentRoot$", root);
    doTest("foo/bar/baz2.txt", "$ContentRoot$$ContentRoot$", root+root);
    doTest("foo/bar/baz3.txt", "$ContentRoot$$ContentRoot$$ContentRoot$", root+root+root);
    doTest("foo/bar/baz4.txt", "$ContentRoot$test", root+"test");
    doTest("foo/bar/baz5.txt", "test$ContentRoot$$ContentRoot$", "test"+root+root);
    doTest("foo/bar/baz6.txt", "test$ContentRoot$test$ContentRoot$", "test"+root+"test"+root);
    doTest("foo/bar/baz7.txt", "$ContentRoot$$ContentRoot$$ContentRoot$test", root+root+root+"test");
  }
}