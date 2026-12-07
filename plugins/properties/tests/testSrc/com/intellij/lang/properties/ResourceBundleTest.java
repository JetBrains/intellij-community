// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.lang.properties;

import com.intellij.lang.properties.psi.PropertiesFile;
import com.intellij.lang.properties.refactoring.rename.ResourceBundleRenamerFactory;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.refactoring.rename.RenameProcessor;
import com.intellij.refactoring.rename.naming.AutomaticRenamerFactory;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Dmitry Batkovich
 */
@TestApplication
public class ResourceBundleTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @Test
  public void testDefaultPropertyFile() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final PsiFile rawDefault = myFixture.addFileToProject("p.properties", "");
    myFixture.addFileToProject("p_en.properties", "");
    ReadAction.run(() -> {
      final PropertiesFile defaultFile = PropertiesImplUtil.getPropertiesFile(rawDefault);
      assertNotNull(defaultFile);
      final PropertiesFile file = defaultFile.getResourceBundle().getDefaultPropertiesFile();
      assertTrue(file.getContainingFile().isEquivalentTo(defaultFile.getContainingFile()));
    });
  }

  @Test
  public void testRenameResourceBundleEntryFile() {
    doTestRenameResourceBundleEntryFile("old_p.properties", "old_p_en.properties",
                                        "new_p.properties", "new_p_en.properties");
  }

  @Test
  public void testRenameResourceBundleEntryFile2() {
    doTestRenameResourceBundleEntryFile("ppp.properties", "ppp_en.properties",
                                        "qqq.properties", "qqq_en.properties");
  }

  @Test
  public void testRenameResourceBundleEntryFile3() {
    doTestRenameResourceBundleEntryFile("p.properties.properties", "p.properties_en.properties",
                                        "p.properties", "p_en.properties");
  }

  @Test
  public void testRenamePropertyKey() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final PsiFile toCheckFile = myFixture.addFileToProject("p.properties", "key=value");
    myFixture.configureFromExistingVirtualFile(myFixture.addFileToProject("p_en.properties", "ke<caret>y=en_value").getVirtualFile());
    EdtTestUtil.runInEdtAndWait(() -> myFixture.renameElementAtCaret("new_key"));
    assertEquals(ReadAction.computeBlocking(() -> toCheckFile.getText()), "new_key=value");
  }

  @Test
  public void testDifferentPropertiesDontCombinedToResourceBundle() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final PsiFile xmlFile = myFixture.addFileToProject("p.xml", """
      <?xml version="1.0" encoding="UTF-8"?>
      <!DOCTYPE properties SYSTEM "http://java.sun.com/dtd/properties.dtd">
      <properties>
      </properties>""");
    final PsiFile propFile = myFixture.addFileToProject("p.properties", "");

    ReadAction.run(() -> {
      final PropertiesFile xmlPropFile = PropertiesImplUtil.getPropertiesFile(xmlFile);
      final PropertiesFile propertiesFile = PropertiesImplUtil.getPropertiesFile(propFile);

      assertNotNull(xmlPropFile);
      assertNotNull(propertiesFile);

      assertEquals(xmlPropFile, assertThat(xmlPropFile.getResourceBundle().getPropertiesFiles()).singleElement().actual());
      assertEquals(propertiesFile, assertThat(propertiesFile.getResourceBundle().getPropertiesFiles()).singleElement().actual());
    });
  }

  private void doTestRenameResourceBundleEntryFile(String fileNameToRenameBefore,
                                                   String fileNameToCheckBefore,
                                                   String fileNameToRenameAfter,
                                                   String fileNameToCheckAfter) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final PsiFile toRenameFile = myFixture.addFileToProject(fileNameToRenameBefore, "");
    final PsiFile toCheck = myFixture.addFileToProject(fileNameToCheckBefore, "");

    EdtTestUtil.runInEdtAndWait(() -> {
      final RenameProcessor processor = new RenameProcessor(myFixture.getProject(), toRenameFile, fileNameToRenameAfter, true, true);
      for (AutomaticRenamerFactory factory : AutomaticRenamerFactory.EP_NAME.getExtensionList()) {
        if (factory instanceof ResourceBundleRenamerFactory) {
          processor.addRenamerFactory(factory);
        }
      }
      processor.run();
    });

    assertEquals(fileNameToCheckAfter, ReadAction.computeBlocking(() -> toCheck.getName()));
  }
}
