// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.i18n;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInspection.LocalInspectionEP;
import com.intellij.lang.LanguageExtensionPoint;
import com.intellij.notification.impl.NotificationGroupEP;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.project.Project;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.components.JBList;
import com.intellij.util.PathUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSharedModuleProjectFixture;
import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSourceRootCodeInsightFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.disposableFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestDataPath("$PROJECT_ROOT/community/plugins/devkit/intellij.devkit.i18n/testData/inspections/pluginXmlI18n")
@TestApplication
public class PluginXmlI18nInspectionTest {
  private static final TestFixture<Project> projectFixture =
    javaSharedModuleProjectFixture(LanguageLevel.JDK_1_7, PluginXmlI18nInspectionTest::addPlatformLibraries);

  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture = javaSourceRootCodeInsightFixture(
    projectFixture, PathManager.getHomePath().replace(File.separatorChar, '/') + DevkitI18nTestUtil.TESTDATA_PATH + "inspections/pluginXmlI18n");

  private final TestFixture<Disposable> testDisposable = disposableFixture();

  private JavaCodeInsightTestFixture myFixture;

  private static void addPlatformLibraries(Module module) {
    addLibrary(module, "core-api", PathUtil.getJarPathForClass(LanguageExtensionPoint.class));
    addLibrary(module, "analysis-api", PathUtil.getJarPathForClass(LocalInspectionEP.class));
    addLibrary(module, "platform-resources", PathManager.getResourceRoot(LocalInspectionEP.class, "/intellij.platform.resources.xml"));
    addLibrary(module, "ide-core", PathUtil.getJarPathForClass(Configurable.class));
    addLibrary(module, "ide-core-impl", PathUtil.getJarPathForClass(NotificationGroupEP.class));
  }

  private static void addLibrary(Module module, String libraryName, String classRoot) {
    File file = new File(classRoot);
    PsiTestUtil.addLibrary(module, libraryName, file.getParent(), file.getName());
  }

  @BeforeEach
  void setUp() {
    myFixture = codeInsightFixture.get();
    myFixture.enableInspections(new PluginXmlI18nInspection());
  }

  @Test
  public void testHighlighting() {
    setupPlatformLibraries202();
    myFixture.addClass("package foo.bar; public class BarAction extends com.intellij.openapi.actionSystem.AnAction { }");

    myFixture.testHighlighting("PluginXmlI18nInspection.xml");
  }

  @Test
  public void testInspectionFix() {
    setupPlatformLibraries202();
    myFixture.addClass("package foo.bar; public class Inspection1 extends com.intellij.codeInspection.LocalInspectionTool { }");
    myFixture.addFileToProject("messages/FooBundle.properties", "");

    myFixture.configureByText("plugin.xml", """
      <idea-plugin>
        <resource-bundle>messages.FooBundle</resource-bundle>  <extensions defaultExtensionNs="com.intellij">
          <localInspection hasStaticDescription="true"
                            shortName="bar"
                            displayName="Foo<caret> bar"
                            groupName="Group"
                            enabledByDefault="true"
                            implementationClass="foo.bar.Inspection1"/>
        </extension>
      </idea-plugin>""");
    IntentionAction action =
      myFixture.getAvailableIntention(DevKitI18nBundle.message("inspections.plugin.xml.i18n.inspection.tag.family.name", "displayName"));
    assertNotNull(action);
    myFixture.launchAction(action);
    myFixture.checkResult("""
                            <idea-plugin>
                              <resource-bundle>messages.FooBundle</resource-bundle>  <extensions defaultExtensionNs="com.intellij">
                                <localInspection hasStaticDescription="true"
                                                 shortName="bar"
                                                 groupName="Group"
                                                 enabledByDefault="true"
                                                 implementationClass="foo.bar.Inspection1" key="inspection.bar.display.name"/>
                              </extension>
                            </idea-plugin>""");
  }

  @Test
  public void testLiveTemplateHighlighting() {
    myFixture.enableInspections(new LiveTemplateI18nInspection());
    myFixture.testHighlighting("templates.xml");
  }

  @Test
  public void testLiveTemplatesFix() {
    myFixture.enableInspections(new LiveTemplateI18nInspection());
    myFixture.addFileToProject("messages/FooBundle.properties", "");
    IntentionAction action = myFixture.getAvailableIntention(DevKitI18nBundle.message("inspections.plugin.xml.i18n.inspection.tag.family.name", "description"),
                                                             "templates_before.xml");
    assertNotNull(action);
    myFixture.launchAction(action);
    myFixture.checkResultByFile("templates_after.xml");
  }

  private void setupPlatformLibraries202() {
    String platformApiJar = PathUtil.getJarPathForClass(JBList.class);
    File file = new File(platformApiJar);
    PsiTestUtil.addLibrary(testDisposable.get(), myFixture.getModule(), "idea:202.123", file.getParent(), file.getName());
  }
}
