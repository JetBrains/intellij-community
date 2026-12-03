// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.navigation;

import com.intellij.codeInsight.daemon.GutterMark;
import com.intellij.codeInsight.navigation.DomGotoRelatedItem;
import com.intellij.codeInsight.navigation.NavigationUtil;
import com.intellij.devkit.core.icons.DevkitCoreIcons;
import com.intellij.icons.AllIcons;
import com.intellij.navigation.GotoRelatedItem;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.components.JBList;
import com.intellij.util.PathUtil;
import org.jetbrains.idea.devkit.DevkitJavaTestsUtil;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaModuleCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

@TestDataPath("$CONTENT_ROOT/testData/navigation/actionDeclaration")
@TestApplication
public class ActionDeclarationRelatedItemLineMarkerProviderTest {
  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture =
    javaModuleCodeInsightFixture(PathManager.getHomePath() + DevkitJavaTestsUtil.TESTDATA_PATH + "navigation/actionDeclaration", true, moduleBuilder -> {
      moduleBuilder.addLibrary("platform-editor", PathUtil.getJarPathForClass(AnAction.class));
      moduleBuilder.addLibrary("platform-ide", PathUtil.getJarPathForClass(JBList.class));
      moduleBuilder.addLibrary("platform-util-ui", PathUtil.getJarPathForClass(AllIcons.class));
    });

  @Test
  public void testActionSingleDeclaration() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyFileToProject("pluginActionSingleDeclaration.xml");

    GutterMark gutter = myFixture.findGutter("MyAction.java");
    ReadAction.runBlocking(() -> {
      DevKitGutterTargetsChecker.checkGutterTargets(gutter,
                                                    buildTooltipText("singleDeclaration") ,
                                                    DevkitCoreIcons.Gutter.Plugin, "action");
    });
  }

  @Test
  public void testActionWithoutId() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyFileToProject("pluginActionWithoutId.xml");

    GutterMark gutter = myFixture.findGutter("MyAction.java");
    ReadAction.runBlocking(() -> {
      DevKitGutterTargetsChecker.checkGutterTargets(gutter,
                                                    buildTooltipText("MyAction"),
                                                    DevkitCoreIcons.Gutter.Plugin, "action");
    });
  }

  @Test
  public void testActionMultipleDeclarations() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyFileToProject("pluginActionMultipleDeclarations.xml");

    GutterMark gutter = myFixture.findGutter("MyAction.java");
    ReadAction.runBlocking(() -> {
      DevKitGutterTargetsChecker.checkGutterTargets(gutter,
                                                    buildTooltipText("firstDeclaration", "secondDeclaration"),
                                                    DevkitCoreIcons.Gutter.Plugin, "action");
    });

    ReadAction.runBlocking(() -> {
      List<GotoRelatedItem> relatedItems = NavigationUtil.collectRelatedItems(myFixture.findClass("MyAction"), SimpleDataContext.EMPTY_CONTEXT);
      assertEquals(2, relatedItems.size());
      DomGotoRelatedItem first = assertInstanceOf(DomGotoRelatedItem.class, relatedItems.get(0));
      assertEquals("DevKit", first.getGroup());
      assertEquals("firstDeclaration", first.getCustomName());
      assertEquals(AllIcons.Actions.AddFile, first.getCustomIcon());
    });
  }

  @Test
  public void testActionGroupMultipleDeclarations() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
     myFixture.copyFileToProject("pluginActionGroupMultipleDeclarations.xml");

    GutterMark gutter = myFixture.findGutter("MyActionGroup.java");
    ReadAction.runBlocking(() -> {
      DevKitGutterTargetsChecker.checkGutterTargets(gutter,
                                                    buildTooltipText("firstDeclaration", "secondDeclaration"),
                                                    DevkitCoreIcons.Gutter.Plugin, "group");
    });
  }

  @Test
  public void testActionGroupClassActionDeclaration() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyFileToProject("pluginActionGroupClassActionDeclaration.xml");

    GutterMark gutter = myFixture.findGutter("MyActionGroup.java");
    ReadAction.runBlocking(() -> {
      DevKitGutterTargetsChecker.checkGutterTargets(gutter,
                                                    buildTooltipText("actionDeclaration"),
                                                    DevkitCoreIcons.Gutter.Plugin, "action");
    });
  }

  @Test
  public void testActionGroupClassActionDeclarationWithoutId() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyFileToProject("pluginActionGroupClassActionDeclarationWithoutId.xml");

    GutterMark gutter = myFixture.findGutter("MyActionGroup.java");
    ReadAction.runBlocking(() -> {
      DevKitGutterTargetsChecker.checkGutterTargets(gutter,
                                                    buildTooltipText("MyActionGroup"),
                                                    DevkitCoreIcons.Gutter.Plugin, "action");
    });
  }

  @Test
  public void testActionClassRegisteredAsActionAndGroupProvidesOnlyTheActionItem() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyFileToProject("pluginActionClassActionAndGroupDeclarations.xml");

    GutterMark gutter = myFixture.findGutter("MyAction.java");
    ReadAction.runBlocking(() -> {
      DevKitGutterTargetsChecker.checkGutterTargets(gutter,
                                                    buildTooltipText("actionDeclaration"),
                                                    DevkitCoreIcons.Gutter.Plugin, "action");
    });
  }

  private static String buildTooltipText(String... actionIds) {
    return "<html><body>" +
           StringUtil.join(actionIds, s -> s + "<br>", "") +
           "</body></html>";
  }
}
