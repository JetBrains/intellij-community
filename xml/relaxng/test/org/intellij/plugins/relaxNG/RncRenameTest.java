/*
 * Copyright 2007 Sascha Weinreuter
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.intellij.plugins.relaxNG;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.refactoring.RefactoringFactory;
import com.intellij.refactoring.RenameRefactoring;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.io.File;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.intellij.plugins.relaxNG.RelaxNgTestFixtureKt.relaxNgFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * @author sweinreuter
 */
@TestApplication
public class RncRenameTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private final TestFixture<RelaxNgTestFixture> relaxNg = relaxNgFixture(codeInsightFixture, "rename/rnc");

  @Test
  public void testRenameDefinition1() {
    doTestRename("rename-definition-1", "bar");
  }

  @Test
  public void testRenameDefinition2() {
    doTestRename("rename-definition-2", "element");
  }

  @Test
  public void testRenameDefinition3() {
    doTestRename("rename-definition-3", "bar");
  }

  @Test
  public void testRenameNsPrefix1() {
    doTestRename("rename-ns-prefix-1", "bar");
  }

  @Test
  public void testRenameDatatypePrefix1() {
    doTestRename("rename-datatype-prefix-1", "bar");
  }

  @Test
  public void testRenameIncludedFile() {
    relaxNg.get().getFixture().copyFileToProject("rename-in-include-ref.rnc");
    
    final Project project = relaxNg.get().getFixture().getProject();
    final RefactoringFactory factory = RefactoringFactory.getInstance(project);

    String fullPath = relaxNg.get().getFixture().getTempDirPath() + "/" + "rename-in-include-ref.rnc";

    final VirtualFile copy = StandardFileSystems.local().refreshAndFindFileByPath(fullPath.replace(File.separatorChar, '/'));
    assert copy != null : "file " + fullPath + " not found";

    final PsiFile file = ReadAction.compute(() -> PsiManager.getInstance(project).findFile(copy));
    assertNotNull(file);

    relaxNg.get().getFixture().configureByFile("rename-in-include.rnc");
    EdtTestUtil.runInEdtAndWait(() -> {
      final RenameRefactoring refactoring = factory.createRename(file, "rename-after.rnc");
      refactoring.setPreviewUsages(false);
      refactoring.setSearchInComments(false);
      refactoring.setSearchInNonJavaFiles(true);
      refactoring.run();
    });
    relaxNg.get().getFixture().checkResultByFile("rename-in-include_after.rnc");

    assertEquals("rename-after.rnc", file.getName());
  }

  private void doTestRename(String name, String newName) {
    relaxNg.get().doTestRename(name, "rnc", newName);
  }
}