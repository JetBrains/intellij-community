// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections;

import com.intellij.codeInspection.LocalInspectionEP;
import com.intellij.devkit.ide.metaInformation.UnknownIdInMetaInformationInspection;
import com.intellij.lang.LanguageExtensionPoint;
import com.intellij.openapi.application.PathManager;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.PathUtil;
import org.jetbrains.idea.devkit.DevkitJavaTestsUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaModuleCodeInsightFixture;

@TestDataPath("$CONTENT_ROOT/testData/inspections/metaInformation")
@TestApplication
public class UnknownIdInMetaInformationInspectionTest {
  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture =
    javaModuleCodeInsightFixture(PathManager.getHomePath() + DevkitJavaTestsUtil.TESTDATA_PATH + "inspections/metaInformation", true, moduleBuilder -> {
      moduleBuilder.addLibrary("core-api", PathUtil.getJarPathForClass(LanguageExtensionPoint.class));
      moduleBuilder.addLibrary("analysis-api", PathUtil.getJarPathForClass(LocalInspectionEP.class));
    });

  @BeforeEach
  void setUp() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(UnknownIdInMetaInformationInspection.class);
  }

  @Test
  public void testUnknownIds() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyDirectoryToProject("", "");
    myFixture.testHighlighting("inspectionDescriptions/metaInformation.json");
  }
}
