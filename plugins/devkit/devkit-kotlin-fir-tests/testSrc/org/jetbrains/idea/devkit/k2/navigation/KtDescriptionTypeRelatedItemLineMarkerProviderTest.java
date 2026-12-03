// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.k2.navigation;

import com.intellij.openapi.application.PathManager;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.idea.devkit.kotlin.DevkitKtTestsUtil;
import org.jetbrains.idea.devkit.navigation.DescriptionTypeRelatedItemLineMarkerFixture;
import org.junit.jupiter.api.Test;

import static org.jetbrains.idea.devkit.navigation.DescriptionTypeRelatedItemLineMarkerFixtureKt.descriptionTypeRelatedItemLineMarkerFixture;

@TestDataPath("/navigation/descriptionType")
@TestApplication
public class KtDescriptionTypeRelatedItemLineMarkerProviderTest {
  private final TestFixture<DescriptionTypeRelatedItemLineMarkerFixture> descriptionType =
    descriptionTypeRelatedItemLineMarkerFixture(PathManager.getHomePath() + DevkitKtTestsUtil.TESTDATA_PATH + "navigation/descriptionType");

  @Test
  public void testKtInspectionDescription() {
    descriptionType.get().doTestInspectionDescription("MyKtWithDescriptionInspection.kt", "MyKtWithDescription.html");
  }
}
