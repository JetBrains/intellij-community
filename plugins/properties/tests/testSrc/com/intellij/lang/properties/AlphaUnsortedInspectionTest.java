// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.lang.properties;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInspection.ex.LocalInspectionToolWrapper;
import com.intellij.lang.properties.codeInspection.unsorted.AlphaUnsortedPropertiesFileInspection;
import com.intellij.lang.properties.codeInspection.unsorted.AlphaUnsortedPropertiesFileInspectionSuppressor;
import com.intellij.lang.properties.psi.PropertiesFile;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.ExtensionTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.util.Collections;
import java.util.Locale;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * @author Dmitry Batkovich
 */
@TestApplication
public class AlphaUnsortedInspectionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(PluginPathManager.getPluginHomePath("properties") + "/tests/testData/alphaUnsorted/");
  }

  @Test
  public void testUnsorted() {
    doTest();
  }

  @Test
  public void testSorted() {
    doTest();
  }

  @Test
  public void testUnsortedSuppressed() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    ExtensionTestUtil.maskExtensions(AlphaUnsortedPropertiesFileInspectionSuppressor.EP_NAME,
                                     Collections.<AlphaUnsortedPropertiesFileInspectionSuppressor>singletonList(new AlphaUnsortedPropertiesFileInspectionSuppressor() {
                                      @Override
                                      public boolean suppressInspectionFor(@NotNull PropertiesFile propertiesFile) {
                                        return propertiesFile.getName().toLowerCase(Locale.ENGLISH).contains("suppress");
                                      }
                                    }), myFixture.getTestRootDisposable());
    doTest();
  }

  @Test
  public void testFix() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureFromExistingVirtualFile(myFixture.addFileToProject("p.properties", """
      a=
      c=
      b=\\r\\n\\
      f""").getVirtualFile());
    myFixture.enableInspections(new AlphaUnsortedPropertiesFileInspection());
    final IntentionAction intention = myFixture.getAvailableIntention("Sort resource bundle files", "p.properties");
    assertNotNull(intention);
    myFixture.launchAction(intention);
    myFixture.checkResult("""
                            a=
                            b=\\r\\n\\
                            f
                            c=""");
  }

  @Test
  public void testFixComments() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureFromExistingVirtualFile(myFixture.addFileToProject("p.properties", """
      a=a
      d=d
      # some comment on "e"
      # this is multiline comment
      e=e
      b=b
      c=b""").getVirtualFile());
    myFixture.enableInspections(new AlphaUnsortedPropertiesFileInspection());
    final IntentionAction intention = myFixture.getAvailableIntention("Sort resource bundle files", "p.properties");
    assertNotNull(intention);
    myFixture.launchAction(intention);
    myFixture.checkResult("""
                            a=a
                            b=b
                            c=b
                            d=d
                            # some comment on "e"
                            # this is multiline comment
                            e=e""");
  }

  private void doTest() {
    EdtTestUtil.runInEdtAndWait(() -> codeInsightFixture.get().testInspection(PlatformTestUtil.getTestName(testName, true), new LocalInspectionToolWrapper(new AlphaUnsortedPropertiesFileInspection())));
  }
}
