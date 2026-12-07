// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.codeStyleSettings;

import com.intellij.application.options.CodeStyle;
import com.intellij.openapi.project.Project;
import com.intellij.psi.codeStyle.CodeStyleSettings;
import com.intellij.psi.codeStyle.CodeStyleSettingsManager;
import com.intellij.psi.codeStyle.ProjectCodeStyleSettingsManager;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jdom.Element;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.ide.codeStyleSettings.LegacyCodeStyleProjectFixtureKt.legacyCodeStyleProjectFixture;
import static com.intellij.psi.codeStyle.CodeStyleScheme.CODE_STYLE_TAG_NAME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ProjectCodeStyleMigrationTest {
  private final TestFixture<Project> projectFixture =
    legacyCodeStyleProjectFixture(CodeStyleTestUtil.getTestDataPath("projectSettingsMigration"));

  @BeforeEach
  void setUp() {
    CodeStyle.dropTemporarySettings(projectFixture.get());
  }

  @AfterEach
  void tearDown() {
    CodeStyle.getSettings(projectFixture.get()).copyFrom(CodeStyleSettings.getDefaults());
  }

  @SuppressWarnings("deprecation")
  @Test
  public void testMigrateDefault() {
    CodeStyleSettingsManager settingsManager = CodeStyleSettingsManager.getInstance(projectFixture.get());
    assertThat(settingsManager).isInstanceOf(ProjectCodeStyleSettingsManager.class);
    CodeStyleSettings projectSettings = settingsManager.getCurrentSettings();
    assertTrue(settingsManager.USE_PER_PROJECT_SETTINGS);
    assertEquals(CodeStyleSettings.getDefaults(), projectSettings);
    Element state = settingsManager.getState();
    Element codeStyle = state.getChild(CODE_STYLE_TAG_NAME);
    assertNull(codeStyle);
  }

  @SuppressWarnings("deprecation")
  @Test
  public void testMigrateChanged() {
    CodeStyleSettingsManager settingsManager = CodeStyleSettingsManager.getInstance(projectFixture.get());
    assertThat(settingsManager).isInstanceOf(ProjectCodeStyleSettingsManager.class);
    CodeStyleSettings projectSettings = settingsManager.getCurrentSettings();
    assertTrue(settingsManager.USE_PER_PROJECT_SETTINGS);
    assertEquals(77, projectSettings.RIGHT_MARGIN);
    assertThat(projectSettings.FIELD_NAME_PREFIX).isNullOrEmpty();
    Element state = settingsManager.getState();
    Element codeStyle = state.getChild(CODE_STYLE_TAG_NAME);
    assertNotNull(codeStyle);
  }
}
