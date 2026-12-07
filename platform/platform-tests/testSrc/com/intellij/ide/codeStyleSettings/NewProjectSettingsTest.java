// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.ide.codeStyleSettings;

import com.intellij.openapi.project.Project;
import com.intellij.psi.codeStyle.CodeStyleSettingsManager;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;

@TestApplication
public class NewProjectSettingsTest {
  private final TestFixture<Project> projectFixture = projectFixture();

  //private final static Map<String,Runnable> ourSetupMap = new HashMap<>();
  //
  //static {
  //  ourSetupMap.put("nonDefaultSettings", () -> {
  //    CodeStyleSettingsManager manager = CodeStyleSettingsManager.getInstance();
  //    manager.USE_PER_PROJECT_SETTINGS = true;
  //    CodeStyleSettings testSettings = CodeStyle.createTestSettings();
  //    manager.setMainProjectCodeStyle(testSettings);
  //    testSettings.setDefaultRightMargin(77);
  //  });
  //}

  @BeforeEach
  void setUp() {
    CodeStyleSettingsManager.getInstance(projectFixture.get()).dropTemporarySettings();
  }

  @AfterEach
  void tearDown() {
    restoreDefaults();
  }

  //@Override
  //protected void setupProject() {
  //  Runnable setupRunnable = ourSetupMap.get(getTestName(true));
  //  if (setupRunnable != null) setupRunnable.run();
  //}

  private void restoreDefaults() {
    restoreDefaults(CodeStyleSettingsManager.getInstance());
    restoreDefaults(CodeStyleSettingsManager.getInstance(projectFixture.get()));
  }

  private static void restoreDefaults(@NotNull CodeStyleSettingsManager manager) {
    manager.USE_PER_PROJECT_SETTINGS = false;
    manager.setMainProjectCodeStyle(null);
  }

  @Test
  public void testNonDefaultSettings() {
    //CodeStyleSettings settings = CodeStyleSettingsManager.getSettings(getProject());
    //CodeStyleSettings appSettings = CodeStyleSettingsManager.getInstance().getMainProjectCodeStyle();
    //assertNotNull(appSettings);
    //assertNotSame(settings, appSettings);
    //assertEquals(settings, appSettings);
  }
}
