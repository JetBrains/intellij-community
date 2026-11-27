// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.javaFX.fxml;

import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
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
import static org.junit.jupiter.api.Assertions.assertNull;

@TestApplication
public class JavaFxSdkSetupNotificationTest {
  private static final String SAMPLE_FXML = "<?import javafx.scene.layout.VBox?>\n<VBox/>";

  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture = javaModuleCodeInsightFixture(PathManager.getHomePath());

  @BeforeEach
  void setUp() {
    setProjectSdk(codeInsightFixture.get(), IdeaTestUtil.getMockJdk17());
  }

  @Test
  public void testJavaFxAsLibrary() {
    ModuleRootModificationUtil.updateModel(codeInsightFixture.get().getModule(), model -> JavaFxFixture.addJavaFxJarAsLibrary(model));
    final EditorNotificationPanel panel =
      configureBySdkAndText(codeInsightFixture.get(), IdeaTestUtil.getMockJdk18(), false, "sample.fxml", SAMPLE_FXML);
    assertNull(panel);
  }

  @Test
  public void testNoJavaFx() {
    final EditorNotificationPanel panel =
      configureBySdkAndText(codeInsightFixture.get(), IdeaTestUtil.getMockJdk17(), false, "sample.fxml", SAMPLE_FXML);
    assertSdkSetupPanelShown(panel, "Setup SDK");
  }
}
