// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections;

import com.intellij.codeInsight.daemon.impl.analysis.XmlUnresolvedReferenceInspection;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInsight.intention.IntentionActionBean;
import com.intellij.codeInspection.LocalInspectionEP;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.options.ConfigurableEP;
import com.intellij.openapi.project.Project;
import com.intellij.psi.impl.source.resolve.reference.PsiReferenceContributorEP;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.PathUtil;
import org.jetbrains.idea.devkit.DevkitJavaTestsUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaModuleCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestDataPath("$CONTENT_ROOT/testData/inspections/pluginXmlExtensionRegistration")
@TestApplication
public class PluginXmlExtensionRegistrationInspectionTest {
  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture =
    javaModuleCodeInsightFixture(PathManager.getHomePath() + DevkitJavaTestsUtil.TESTDATA_PATH + "inspections/pluginXmlExtensionRegistration", true, moduleBuilder -> {
      moduleBuilder.addLibrary("platform-core", PathUtil.getJarPathForClass(Project.class));
      moduleBuilder.addLibrary("ide-core", PathUtil.getJarPathForClass(ConfigurableEP.class));
      moduleBuilder.addLibrary("platform-core-impl", PathUtil.getJarPathForClass(PsiReferenceContributorEP.class));
      moduleBuilder.addLibrary("platform-analysis", PathUtil.getJarPathForClass(IntentionActionBean.class));
      moduleBuilder.addLibrary("platform-util-base", PathUtil.getJarPathForClass(IncorrectOperationException.class));
      moduleBuilder.addLibrary("platform-resources", PathManager.getResourceRoot(LocalInspectionEP.class, "/intellij.platform.resources.xml"));
    });

  @BeforeEach
  void setUp() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(PluginXmlExtensionRegistrationInspection.class, XmlUnresolvedReferenceInspection.class);
  }

  @Test
  public void testStatusBarWidgetFactoryEP() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting("statusBarWidgetFactory.xml");
  }

  @Test
  public void testConfigurableEP() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting("configurableEP.xml", "bundle.properties");
  }

  @Test
  public void testLanguageExtensions() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting("languageExtensions.xml");
  }

  @Test
  public void testLanguageAddLanguageTagFix() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    IntentionAction action =
      myFixture.getAvailableIntention("Add language tag",
                                      "languageAddLanguageTagFix.xml");
    assertNotNull(action);
    EdtTestUtil.runInEdtAndWait(() -> myFixture.checkPreviewAndLaunchAction(action));
    myFixture.checkResultByFile("languageAddLanguageTagFix_after.xml");
  }

  @Test
  public void testLanguageAddLanguageAttributeForCompletionContributorEPFix() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    IntentionAction action =
      myFixture.getAvailableIntention("Define language attribute",
                                      "addLanguageAttributeForCompletionContributorEPFix.xml");
    assertNotNull(action);
    EdtTestUtil.runInEdtAndWait(() -> myFixture.checkPreviewAndLaunchAction(action));
    myFixture.checkResultByFile("addLanguageAttributeForCompletionContributorEPFix_after.xml");
  }

  @Test
  public void testStubElementTypeHolder() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting("stubElementTypeHolder.xml");
  }

  @Test
  public void testInspectionMappings() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting("inspectionMapping.xml", "bundle.properties");
  }

  @Test
  public void testInspectionMappingsWithDefaultBundle() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting("inspectionMappingWithDefaultBundle.xml", "bundle.properties");
  }

  @Test
  public void testRedundantServiceInterfaceClass() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting("redundantServiceInterfaceClass.xml");
  }

  @Test
  public void testPreloadPreloadProhibitedService() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting("preloadProhibitedService.xml");
  }

  @Test
  public void testIntentionActionDescriptionDirectoryName() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addClass("public class MyIntentionAction {}");
    myFixture.testHighlighting("intentionActionDescriptionDirectoryName.xml");
  }
}
