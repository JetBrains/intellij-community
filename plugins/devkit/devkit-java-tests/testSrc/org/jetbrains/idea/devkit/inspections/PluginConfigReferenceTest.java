// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections;

import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupElementPresentation;
import com.intellij.codeInspection.LocalInspectionEP;
import com.intellij.diagnostic.ITNReporter;
import com.intellij.icons.AllIcons;
import com.intellij.notification.impl.NotificationGroupEP;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.extensions.BaseExtensionPointName;
import com.intellij.openapi.module.ModuleType;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.options.advanced.AdvancedSettings;
import com.intellij.openapi.util.Iconable;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.registry.RegistryManager;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.components.JBList;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.PathUtil;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.idea.devkit.DevkitJavaTestsUtil;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaModuleCodeInsightFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestDataPath("$CONTENT_ROOT/testData/references/pluginConfigReference")
@TestApplication
public class PluginConfigReferenceTest {
  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture =
    javaModuleCodeInsightFixture(PathManager.getHomePath() + DevkitJavaTestsUtil.TESTDATA_PATH + "references/pluginConfigReference", true, moduleBuilder -> {
      moduleBuilder.setLanguageLevel(LanguageLevel.JDK_1_8);
      moduleBuilder.addLibrary("platform-core", PathUtil.getJarPathForClass(RegistryManager.class));
      moduleBuilder.addLibrary("platform-ide", PathUtil.getJarPathForClass(JBList.class));
      moduleBuilder.addLibrary("platform-ide-impl", PathUtil.getJarPathForClass(ITNReporter.class));
      moduleBuilder.addLibrary("platform-util-base", PathUtil.getJarPathForClass(IncorrectOperationException.class));
      moduleBuilder.addLibrary("platform-util", PathUtil.getJarPathForClass(Iconable.class));
      moduleBuilder.addLibrary("platform-analysis", PathUtil.getJarPathForClass(LocalInspectionEP.class));
      moduleBuilder.addLibrary("platform-resources", PathManager.getResourceRoot(LocalInspectionEP.class, "/intellij.platform.resources.xml"));
      moduleBuilder.addLibrary("platform-ide-core", PathUtil.getJarPathForClass(Configurable.class));
      moduleBuilder.addLibrary("platform-ide-core-impl", PathUtil.getJarPathForClass(NotificationGroupEP.class));
      moduleBuilder.addLibrary("platform-editor", PathUtil.getJarPathForClass(AdvancedSettings.class));
      moduleBuilder.addLibrary("platform-extensions", PathUtil.getJarPathForClass(BaseExtensionPointName.class));
    });

  @Test
  public void testRegistryKeyIdHighlighting() {
    doHighlightingTest("RegistryKeyId.java",
                       "registryKeyId.xml");
  }

  @Test
  public void testRegistryKeyIdCompletion() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    //currently, there are over 1000 keys in registry
    Registry.get("ide.completion.variant.limit").setValue(10_000, myFixture.getTestRootDisposable());
    final List<String> variants = myFixture.getCompletionVariants("RegistryKeyIdCompletion.java",
                                                                  "registryKeyId.xml");
    assertThat(variants).contains("my.plugin.key", "ide.popup.auto.delay");

    final LookupElementPresentation plugin = getLookupElementPresentation("my.plugin.key");
    assertEquals(" My description", plugin.getTailText());
    assertEquals("myDefaultValue", plugin.getTypeText());
    assertEquals(AllIcons.Nodes.PluginRestart, plugin.getIcon());

    final LookupElementPresentation properties = getLookupElementPresentation("ide.popup.auto.delay");
    assertEquals(" The delay in milliseconds before a sub-popup is automatically shown.", properties.getTailText());
    assertEquals("500", properties.getTypeText());
    assertEquals(AllIcons.Nodes.Plugin, properties.getIcon());
  }

  @Test
  public void testExperimentalFeatureIdHighlighting() {
    doHighlightingTest("ExperimentalFeatureId.java",
                       "experimentalFeatureId.xml");
  }

  @Test
  public void testExperimentalFeatureIdCompletion() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    final List<String> variants = myFixture.getCompletionVariants("ExperimentalFeatureIdCompletion.java",
                                                                  "experimentalFeatureId.xml");
    assertThat(variants).contains("my.feature.id", "my.internal.feature.id");

    final LookupElementPresentation feature = getLookupElementPresentation("my.feature.id");
    assertFalse(feature.isItemTextBold());
    assertEquals(" Feature ID Description", feature.getTailText());
    assertEquals("100%", feature.getTypeText());
    assertEquals(AllIcons.Nodes.PluginRestart, feature.getIcon());

    final LookupElementPresentation internal = getLookupElementPresentation("my.internal.feature.id");
    assertTrue(internal.isItemTextBold());
    assertEquals(" No Description", internal.getTailText());
    assertEquals("", internal.getTypeText());
    assertEquals(AllIcons.Nodes.Plugin, internal.getIcon());
  }

  @Test
  public void testAdvancedSettingsIdHighlighting() {
    doHighlightingTest("AdvancedSettingsId.java",
                       "advancedSettingsId.xml");
  }

  @Test
  public void testAdvancedSettingsIdCompletion() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    final List<String> variants = myFixture.getCompletionVariants("AdvancedSettingsIdCompletion.java",
                                                                  "advancedSettingsId.xml");
    assertThat(variants).contains("advancedSettingId", "advancedSettingId2");

    final LookupElementPresentation setting = getLookupElementPresentation("advancedSettingId");
    assertEquals("defaultValue", setting.getTypeText());
    assertEquals(AllIcons.General.Settings, setting.getIcon());
  }

  @Test
  public void testNotificationGroupIdHighlighting() {
    doHighlightingTest("NotificationGroupId.java",
                       "notificationGroupId.xml");
  }

  @Test
  public void testNotificationGroupIdCompletion() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    final List<String> variants = myFixture.getCompletionVariants("NotificationGroupIdCompletion.java",
                                                                  "notificationGroupId.xml");
    assertThat(variants).contains("my.balloon", "my.toolwindow");

    final LookupElementPresentation balloon = getLookupElementPresentation("my.balloon");
    assertNull(balloon.getTailText());
    assertEquals("BALLOON", balloon.getTypeText());
    assertEquals(AllIcons.Ide.Notification.NoEvents, balloon.getTypeIcon());

    final LookupElementPresentation toolwindow = getLookupElementPresentation("my.toolwindow");
    assertEquals(" (my.toolwindow.id)", toolwindow.getTailText());
    assertEquals("TOOL_WINDOW", toolwindow.getTypeText());
    assertNull(toolwindow.getTypeIcon());
  }

  @Test
  public void testExtensionPointHighlighting() {
    doHighlightingTest("ExtensionPointReference.java",
                       "extensionPointReference.xml");
  }

  @Test
  public void testExtensionPointCompletion() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    List<String> variants = myFixture.getCompletionVariants("ExtensionPointReferenceCompletion.java",
                                                            "extensionPointReference.xml");

    assertThat(variants).contains("plugin.id.ep.name", "ep.qualified.name");

    final LookupElementPresentation epPresentation = getLookupElementPresentation("plugin.id.ep.name");
    assertTrue(epPresentation.isItemTextBold());
    assertEquals(" (extensionPointReference.xml)", epPresentation.getTailText());
    assertEquals(myFixture.getModule().getName(), epPresentation.getTypeText());
    assertEquals(ModuleType.get(myFixture.getModule()).getIcon(), epPresentation.getTypeIcon());
    assertTrue(epPresentation.isTypeIconRightAligned());
  }

  private void doHighlightingTest(String... filePaths) {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(new UnresolvedPluginConfigReferenceInspection());
    myFixture.testHighlighting(filePaths);
  }

  private LookupElementPresentation getLookupElementPresentation(String lookupString) {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    final LookupElement lookupElement = ContainerUtil.find(myFixture.getLookupElements(),
                                                           element -> element.getLookupString().equals(lookupString));
    assertNotNull(lookupElement, lookupString);
    return LookupElementPresentation.renderElement(lookupElement);
  }
}
