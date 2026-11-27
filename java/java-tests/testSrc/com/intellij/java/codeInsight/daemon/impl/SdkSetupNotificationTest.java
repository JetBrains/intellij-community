// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.java.codeInsight.daemon.impl;

import com.intellij.codeInsight.daemon.impl.JavaProjectSdkSetupValidator;
import com.intellij.idea.TestFor;
import com.intellij.openapi.application.PathManager;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.EditorNotificationPanel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.java.codeInsight.daemon.impl.SdkSetupNotificationTestUtil.assertSdkSetupPanelShown;
import static com.intellij.java.codeInsight.daemon.impl.SdkSetupNotificationTestUtil.configureBySdkAndText;
import static com.intellij.java.codeInsight.daemon.impl.SdkSetupNotificationTestUtil.setProjectSdk;
import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaModuleCodeInsightFixture;
import static org.assertj.core.api.Assertions.assertThat;

@TestApplication
@TestFor(classes = JavaProjectSdkSetupValidator.class)
public class SdkSetupNotificationTest {
  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture = javaModuleCodeInsightFixture(PathManager.getHomePath());

  @BeforeEach
  void setUp() {
    setProjectSdk(codeInsightFixture.get(), IdeaTestUtil.getMockJdk17());
  }

  @Test
  public void testProjectSdk() {
    final EditorNotificationPanel panel =
      configureBySdkAndText(codeInsightFixture.get(), IdeaTestUtil.getMockJdk18(), false, "Sample.java", "class Sample {}");
    assertThat(panel).isNull();
  }

  @Test
  public void testNoProjectSdk() {
    final EditorNotificationPanel panel = configureBySdkAndText(codeInsightFixture.get(), null, false, "Sample.java", "class Sample {}");
    assertSdkSetupPanelShown(panel, "Setup SDK");
  }

  @Test
  public void testModuleSdk() {
    final EditorNotificationPanel panel =
      configureBySdkAndText(codeInsightFixture.get(), IdeaTestUtil.getMockJdk18(), true, "Sample.java", "class Sample {}");
    assertThat(panel).isNull();
  }

  @Test
  public void testNoModuleSdk() {
    final EditorNotificationPanel panel = configureBySdkAndText(codeInsightFixture.get(), null, true, "Sample.java", "class Sample {}");
    assertSdkSetupPanelShown(panel, "Setup SDK");
  }
}
