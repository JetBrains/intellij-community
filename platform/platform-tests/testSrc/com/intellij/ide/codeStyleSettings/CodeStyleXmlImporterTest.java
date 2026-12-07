// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.ide.codeStyleSettings;

import com.intellij.openapi.options.SchemeImportException;
import com.intellij.openapi.project.Project;
import com.intellij.psi.codeStyle.CodeStyleSettings;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class CodeStyleXmlImporterTest {
  private static final String TEST_DIR = CodeStyleTestUtil.getTestDataPath("importSettings");
  private static final TestFixture<Project> projectFixture = projectFixture();

  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true);
  }

  @Test
  public void testStandardCodeStyleXml() throws SchemeImportException {
    CodeStyleSettings settings= CodeStyleTestUtil.importSettings(projectFixture.get(), TEST_DIR + testName + ".xml");
    assertEquals(false, settings.AUTODETECT_INDENTS);
    assertEquals(60, settings.getDefaultRightMargin());
  }

  @Test
  public void testProjectCodeStyleSettings() throws SchemeImportException {
    CodeStyleSettings settings= CodeStyleTestUtil.importSettings(projectFixture.get(), TEST_DIR + testName + ".xml");
    assertEquals(40, settings.getDefaultRightMargin());
    assertEquals(true, settings.WRAP_WHEN_TYPING_REACHES_RIGHT_MARGIN);
    assertEquals(true, settings.FORMATTER_TAGS_ENABLED);
    assertEquals(true, settings.FORMATTER_TAGS_ACCEPT_REGEXP);
  }

  @Test
  public void testNewProjectSettings() throws SchemeImportException {
    CodeStyleSettings settings = CodeStyleTestUtil.importSettings(projectFixture.get(), TEST_DIR + testName + ".xml");
    assertThat(settings.getDefaultRightMargin()).isEqualTo(140);
    assertThat(settings.FORMATTER_TAGS_ENABLED).isTrue();
  }
}
