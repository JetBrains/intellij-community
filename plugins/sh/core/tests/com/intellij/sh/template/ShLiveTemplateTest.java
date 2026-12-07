// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.sh.template;

import com.intellij.codeInsight.lookup.Lookup;
import com.intellij.codeInsight.lookup.LookupManager;
import com.intellij.codeInsight.lookup.impl.LookupImpl;
import com.intellij.codeInsight.template.impl.TemplateManagerImpl;
import com.intellij.codeInsight.template.impl.TemplateState;
import com.intellij.codeInsight.template.impl.actions.ListTemplatesAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@TestApplication
public class ShLiveTemplateTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @Test
  public void testForiExpression() {
    doTest("fori<caret>", "for i in {1..5} ; do\n    \ndone");
  }

  @Test
  public void testCmd() {
    doTest("cmd<caret>", "`command`");
  }

  @Test
  public void testCmdCheckResult() {
    doTest("cmd success check<caret>", "if [[ $? == 0 ]]; then\n    echo \"Succeed\"\nelse\n    echo \"Failed\"\nfi");
  }

  @Test
  public void testTarCompress() {
    doTest("tar compress<caret>", "tar -czvf /path/to/archive.tar.gz /path/to/directory");
  }

  @Test
  public void testTarDecompress() {
    doTest("tar decompress<caret>", "tar -C /extract/to/path -xzvf /path/to/archive.tar.gz");
  }

  @Test
  public void testMkdir() {
    doTest("mkdir<caret>", "mkdir \"dirname\"");
  }

  @Test
  public void testGitBranchCreate() {
    doTest("git branch create<caret>", "git checkout -b branch_name");
  }

  @Test
  public void testGitPush() {
    doTest("git push<caret>", "git push origin branch_name");
  }

  @Test
  public void testGitCommit() {
    doTest("git commit<caret>", "git commit -m \"commit_message\"");
  }

  @Test
  public void testCurl() {
    doTest("curl<caret>", "curl --request GET -sL \\\n     --url 'http://example.com'\\\n     --output './path/to/file'");
  }

  @Test
  public void testRm() {
    doTest("rm<caret>", "rm -f ./path/file");
  }

  @Test
  public void testFind() {
    doTest("find<caret>", "find ./path -type f -name \"file_name\"");
  }

  @Test
  public void testXargs() {
    doTest("xargs<caret>", " | xargs command");
  }

  @Test
  public void testHeredoc() {
    doTest("heredoc<caret>", "<<EOF\n    text\nEOF");
  }

  @Test
  public void testKernelInfo() {
    doTest("system kernel info<caret>", "uname -a");
  }

  @Test
  public void testLinuxInfo() {
    doTest("system info linux<caret>", "lsb_release -a");
  }

  @Test
  public void testMacOSInfo() {
    doTest("system info mac<caret>", "sw_vers");
  }

  @Test
  public void testComment() {
    doTestEmptyLookup("echo stuff # this a<caret>");
  }

  private void doTestEmptyLookup(String actual) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", actual);
    final Editor editor = myFixture.getEditor();
    final Project project = editor.getProject();
    assertNotNull(project);
    EdtTestUtil.runInEdtAndWait(() -> {
      new ListTemplatesAction().actionPerformedImpl(project, editor);
      final LookupImpl lookup = (LookupImpl) LookupManager.getActiveLookup(editor);
      assertNull(lookup);
    });
  }

  private void doTest(String actual, String expected) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", actual);
    final Editor editor = myFixture.getEditor();
    final Project project = editor.getProject();
    assertNotNull(project);
    EdtTestUtil.runInEdtAndWait(() -> {
      new ListTemplatesAction().actionPerformedImpl(project, editor);
      final LookupImpl lookup = (LookupImpl) LookupManager.getActiveLookup(editor);
      assertNotNull(lookup);
      lookup.finishLookup(Lookup.NORMAL_SELECT_CHAR);
      TemplateState template = TemplateManagerImpl.getTemplateState(editor);
      if (template != null) {
        Disposer.dispose(template);
      }
    });
    myFixture.checkResult(expected);
  }
}