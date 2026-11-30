// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.lang.properties;

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.lang.properties.psi.PropertiesFile;
import com.intellij.lang.properties.psi.Property;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.refactoring.BaseRefactoringProcessor;
import com.intellij.refactoring.rename.RenameProcessor;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.heavyJavaCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class RenamePropertyTest {
  private final TestFixture<HeavyJavaCodeInsightFixture> heavyFixture =
    heavyJavaCodeInsightFixture(PluginPathManager.getPluginHomePath("java-i18n") + "/");

  @Test
  public void testBundle() {
    doTest("xxx.properties","a.b","c.d");
  }

  @Test
  public void testNamesConflict() {
    try {
      doTest("xxx.properties","a.b","c.d");
      fail("Conflict was not detected");
    }
    catch (BaseRefactoringProcessor.ConflictsInTestsException e) {
      assertEquals("New property name 'c.d' hides existing property", e.getMessage());
      return;
    }
    fail("Conflict was not detected");
  }


  private void doTest(final String fileName, final String key, final String newName) {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    fixture.doMultiFileTest("/testData/rename/" + fixture.getTestName(true), null, true,
                            (rootDir, rootAfter) -> performAction(rootDir, fileName, key, newName));
  }


  private void performAction(final VirtualFile rootDir, String fileName, String key, String newName) {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    Project project = fixture.getProject();
    VirtualFile child = rootDir.findChild(fileName);

    PropertiesFile file = (PropertiesFile)fixture.getPsiManager().findFile(child);
    Property property = (Property)file.findPropertyByKey(key);

    new RenameProcessor(project, property, newName, true, true).run();
    PsiDocumentManager.getInstance(project).commitAllDocuments();
    FileDocumentManager.getInstance().saveAllDocuments();
  }
}
