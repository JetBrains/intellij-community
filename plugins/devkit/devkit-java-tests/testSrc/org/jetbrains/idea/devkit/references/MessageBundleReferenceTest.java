// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.references;

import com.intellij.lang.properties.codeInspection.unused.UnusedPropertyInspection;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.components.State;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.components.JBList;
import com.intellij.util.ArrayUtil;
import com.intellij.util.PathUtil;
import org.jetbrains.idea.devkit.DevkitJavaTestsUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.BeforeEach;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaModuleCodeInsightFixture;
import static org.assertj.core.api.Assertions.assertThat;

@TestDataPath("$CONTENT_ROOT/testData/references/messageBundle")
@TestApplication
public class MessageBundleReferenceTest {
  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture =
    javaModuleCodeInsightFixture(PathManager.getHomePath() + DevkitJavaTestsUtil.TESTDATA_PATH + "references/messageBundle", true, moduleBuilder -> {
      moduleBuilder.addLibrary("platform-projectModel", PathUtil.getJarPathForClass(State.class));
      moduleBuilder.addLibrary("platform-ide", PathUtil.getJarPathForClass(JBList.class));
    });

  private String testMethodName;

  @BeforeEach
  void setUpTestName(TestInfo testInfo) {
    testMethodName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false);
  }

  @Test
  public void testIconTooltipKeyImplicitUsage() {
    doHighlightImplicitUsagesTest();
  }

  @Test
  public void testPluginDescriptionKeyImplicitUsage() {
    doHighlightImplicitUsagesTest("PluginDescriptionKeyImplicitUsage.xml");
  }

  @Test
  public void testActionOrGroupImplicitUsage() {
    doHighlightImplicitUsagesTest("ActionOrGroupImplicitUsage.xml");
  }

  @Test
  public void testToolWindowIdImplicitUsage() {
    doHighlightImplicitUsagesTest("ToolWindowIdImplicitUsage.xml");
  }

  @Test
  public void testExportableIdImplicitUsage() {
    doHighlightImplicitUsagesTest("ExportableIdImplicitUsage.java");
  }

  @Test
  public void testAdvancedSettingImplicitUsage() {
    doHighlightImplicitUsagesTest("AdvancedSettingImplicitUsage.xml");
  }

  @Test
  public void testNoImplicitUsageWrongFilename() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(new UnusedPropertyInspection());
    myFixture.testHighlighting("NoImplicitUsageWrongFilename.properties");
  }

  private void doHighlightImplicitUsagesTest(String... additionalFiles) {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String testName = testMethodName;

    myFixture.enableInspections(new UnusedPropertyInspection());
    myFixture.testHighlighting(ArrayUtil.prepend(testName + "Bundle.properties", additionalFiles));
  }

  @Test
  public void testToolWindowIdCompletionVariants() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyFileToProject("ToolWindowIdImplicitUsage.xml");
    myFixture.configureByText("MyBundle.properties", "toolwindow.stripe.<caret>");

    myFixture.completeBasic();
    assertThat(myFixture.getLookupElementStrings()).containsExactlyInAnyOrder("myToolWindowId", "myToolWindowId_With_Spaces");
  }

  @Test
  public void testExportableIdCompletionVariants() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyFileToProject("ExportableIdImplicitUsage.java");
    myFixture.configureByText("MyBundle.properties", "exportable.<caret>.presentable.name");

    myFixture.completeBasic();
    assertThat(myFixture.getLookupElementStrings()).contains("MyStateName");
  }

  @Test
  public void testPluginIdCompletionVariants() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyFileToProject("PluginDescriptionKeyImplicitUsage.xml");
    myFixture.configureByText("MyBundle.properties", "plugin.<caret>.description");

    myFixture.completeBasic();
    assertThat(myFixture.getLookupElementStrings()).contains("my.plugin.id");
  }

  @Test
  public void testAdvancedSettingIdCompletionVariants() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyFileToProject("AdvancedSettingImplicitUsage.xml");
    myFixture.configureByText("MyBundle.properties", "advanced.setting.<caret>");

    myFixture.completeBasic();
    assertThat(myFixture.getLookupElementStrings()).contains("my.advanced.setting.id", "my.another.advanced.setting.id");
  }
}