// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInspection.LocalInspectionEP;
import com.intellij.lang.LanguageExtensionPoint;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.ModifiableModuleModel;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.PathUtil;
import org.jetbrains.idea.devkit.DevkitJavaTestsUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaModuleCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestDataPath("$CONTENT_ROOT/testData/inspections/inspectionDescription")
@TestApplication
public class InspectionDescriptionNotFoundInspectionTest {
  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture =
    javaModuleCodeInsightFixture(PathManager.getHomePath() + DevkitJavaTestsUtil.TESTDATA_PATH + "inspections/inspectionDescription", true, moduleBuilder -> {
      moduleBuilder.addLibrary("core-api", PathUtil.getJarPathForClass(LanguageExtensionPoint.class));
      moduleBuilder.addLibrary("analysis-api", PathUtil.getJarPathForClass(LocalInspectionEP.class));
    });

  @BeforeEach
  void setUp() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(InspectionDescriptionNotFoundInspection.class);
  }

  @Test
  public void testHighlightingForDescription() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting("MyInspection.java");
  }

  @Test
  public void testHighlightingForDescriptionCustomShortName() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting("MyInspectionCustomShortName.java");
  }

  @Test
  public void testOverridePathMethod() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting("MyOverridePathMethodInspection.java");
  }

  @Test
  public void testWithDescription() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyDirectoryToProject("inspectionDescriptions", "inspectionDescriptions");
    myFixture.testHighlighting("MyWithDescriptionInspection.java");
  }

  @Test
  public void testWithDescriptionAndShortNameInBase() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyDirectoryToProject("inspectionDescriptions", "inspectionDescriptions");
    myFixture.testHighlighting("MyWithDescriptionAndShortNameInBaseInspection.java");
  }

  @Test
  public void testWithDescriptionCustomShortName() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyDirectoryToProject("inspectionDescriptions", "inspectionDescriptions");
    myFixture.testHighlighting("MyWithDescriptionCustomShortNameInspection.java");
    myFixture.testHighlighting("MyWithDescriptionCustomConstantShortNameInspection.java");
    myFixture.testHighlighting("MyWithDescriptionCustomMethodInvokingShortNameInspection.java");
  }

  @Test
  public void testWithDescriptionXmlRegisteredNotFound() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyDirectoryToProject("inspectionDescriptions", "inspectionDescriptions");
    myFixture.copyDirectoryToProject("resources", "resources");
    myFixture.testHighlighting("MyRegisteredInspection.java");
  }

  @Test
  public void testWithDescriptionXmlRegisteredOk() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyDirectoryToProject("inspectionDescriptions", "inspectionDescriptions");
    myFixture.copyDirectoryToProject("resources", "resources");
    myFixture.testHighlighting("MyRegisteredCorrectlyInspection.java");
  }

  @Test
  public void testWithDescriptionXmlRegisteredInIntelliJModule() throws Exception {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    ModifiableModuleModel model = ReadAction.computeBlocking(() -> ModuleManager.getInstance(myFixture.getProject()).getModifiableModel());
    model.renameModule(myFixture.getModule(), "intellij.java.analysis.impl");
    WriteAction.run(model::commit);

    myFixture.copyDirectoryToProject("inspectionDescriptions", "inspectionDescriptions");
    myFixture.copyDirectoryToProject("intellijModuleResources", "resources");
    myFixture.testHighlighting("MyIntelliJModuleInspection.java");
  }

  @Test
  public void testQuickFix() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("MyQuickFixInspection.java");
    IntentionAction item = myFixture.findSingleIntention("Create description file MyQuickFix.html");
    myFixture.launchAction(item);

    VirtualFile path = myFixture.findFileInTempDir("inspectionDescriptions/MyQuickFix.html");
    assertNotNull(path);
    assertTrue(path.exists());
  }
}
