// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.k2.navigation;

import com.intellij.openapi.application.PathManager;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.idea.devkit.kotlin.DevkitKtTestsUtil;
import org.jetbrains.idea.devkit.navigation.ExtensionPointDeclarationFixture;
import org.junit.jupiter.api.Test;

import static org.jetbrains.idea.devkit.navigation.ExtensionPointDeclarationFixtureKt.extensionPointDeclarationFixture;

@TestDataPath("/navigation/extensionPointDeclaration")
@TestApplication
public class KtExtensionPointDeclarationRelatedItemLineMarkerProviderTest {
  private final TestFixture<ExtensionPointDeclarationFixture> extensionPoint =
    extensionPointDeclarationFixture(PathManager.getHomePath() + DevkitKtTestsUtil.TESTDATA_PATH + "navigation/extensionPointDeclaration", ".kt");

  @Test
  public void testMyInterface() {
    extensionPoint.get().doTestMyInterface();
  }

  @Test
  public void testMyClass() {
    extensionPoint.get().doTestMyClass();
  }

  @Test
  public void testMyWithImplementsInterface() {
    extensionPoint.get().doTestMyWithImplementsInterface();
  }

  @Test
  public void testMyBeanClassInterface() {
    extensionPoint.get().doTestMyBeanClassInterface();
  }

  @Test
  public void testMyMultipleEPsInterface() {
    extensionPoint.get().doTestMyMultipleEPsInterface();
  }
}
