/*
 * Copyright 2000-2015 JetBrains s.r.o.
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
package com.intellij.lang.properties;

import com.intellij.lang.properties.editor.ResourceBundlePropertiesUpdateManager;
import com.intellij.lang.properties.psi.PropertiesFile;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Dmitry Batkovich
 */
@TestApplication
public class ResourceBundleEditorInsertManagerTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true);
    codeInsightFixture.get().setTestDataPath(PluginPathManager.getPluginHomePath("properties") + "/tests/testData/insertManager/");
  }

  @Test
  public void testIsAlphaSorted() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(testName + "/p.properties");
    myFixture.configureByFile(testName + "/p_en.properties");
    myFixture.configureByFile(testName + "/p_fr.properties");
    final PsiFile file = myFixture.configureByFile(testName + "/p_ru.properties");
    ReadAction.run(() -> {
      final PropertiesFile propertiesFile = PropertiesImplUtil.getPropertiesFile(file);
      final ResourceBundlePropertiesUpdateManager
        manager = new ResourceBundlePropertiesUpdateManager(propertiesFile.getResourceBundle());
      manager.reload();
      assertTrue(manager.isAlphaSorted());
    });
  }

  @Test
  public void testAddToAlphaOrdered() {
    doTest(new TestAction() {
      @Override
      public void doTestAction(PropertiesFile baseFile, PropertiesFile translationFile, ResourceBundlePropertiesUpdateManager manager) {
        assertTrue(manager.isAlphaSorted());
        manager.insertNewProperty("l", "v");
        manager.insertOrUpdateTranslation("d", "v", baseFile);
        manager.insertOrUpdateTranslation("r", "v", translationFile);
        manager.insertNewProperty("a", "v");
        manager.insertOrUpdateTranslation("a", "v", translationFile);
        manager.insertNewProperty("z", "v");
        manager.insertOrUpdateTranslation("z", "v", translationFile);
        manager.insertOrUpdateTranslation("l", "v", translationFile);
        manager.insertOrUpdateTranslation("e", "v", translationFile);
        manager.insertOrUpdateTranslation("t", "v", baseFile);
      }
    });
  }

  @Test
  public void testAddToOrdered() {
    doTest(new TestAction() {
      @Override
      public void doTestAction(PropertiesFile baseFile, PropertiesFile translationFile, ResourceBundlePropertiesUpdateManager manager) {
        assertFalse(manager.isAlphaSorted());
        manager.insertNewProperty("bnm", "v");
        manager.insertNewProperty("uio", "v");
        manager.insertOrUpdateTranslation("uio", "v", translationFile);
        manager.insertOrUpdateTranslation("qwe", "v", translationFile);
        manager.insertOrUpdateTranslation("zxc", "v", baseFile);
      }
    });
  }

  @Test
  public void testAddToUnordered() {
    doTest(new TestAction() {
      @Override
      public void doTestAction(PropertiesFile baseFile, PropertiesFile translationFile, ResourceBundlePropertiesUpdateManager manager) {
        assertFalse(manager.isAlphaSorted());
        manager.insertOrUpdateTranslation("bnm", "v", translationFile);
        manager.insertNewProperty("ghj", "v");
        manager.insertOrUpdateTranslation("ghj", "v", translationFile);
        manager.insertNewProperty("uio", "v");
        manager.insertOrUpdateTranslation("uio", "v", translationFile);
      }
    });
  }

  private void doTest(final TestAction testAction) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final PsiFile baseFile = myFixture.configureByFile(testName + "/p.properties");
    final PsiFile translationFile = myFixture.configureByFile(testName + "/p_en.properties");
    final PropertiesFile basePropertiesFile = ReadAction.computeBlocking(() -> PropertiesImplUtil.getPropertiesFile(baseFile));
    assertNotNull(basePropertiesFile);
    final ResourceBundle bundle = ReadAction.computeBlocking(() -> basePropertiesFile.getResourceBundle());
    final ResourceBundlePropertiesUpdateManager manager = ReadAction.computeBlocking(() -> new ResourceBundlePropertiesUpdateManager(bundle));
    assertInstanceOf(ResourceBundlePropertiesUpdateManager.class, manager);
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> testAction.doTestAction(basePropertiesFile, PropertiesImplUtil.getPropertiesFile(translationFile),
                                              manager));
    myFixture.checkResultByFile(testName + "/p.properties", testName + "/p-after.properties", true);
    myFixture.checkResultByFile(testName + "/p_en.properties", testName + "/p-after_en.properties",true);
  }

  private interface TestAction {
    void doTestAction(PropertiesFile baseFile, PropertiesFile translationFile, ResourceBundlePropertiesUpdateManager manager);
  }
}
