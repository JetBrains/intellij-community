// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.navigation.structure;

import com.intellij.icons.AllIcons;
import com.intellij.ide.util.treeView.smartTree.TreeElement;
import com.intellij.ide.util.treeView.smartTree.TreeElementWrapper;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.StructureViewComponentTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.components.JBList;
import com.intellij.util.PathUtil;
import com.intellij.util.ui.tree.TreeUtil;
import com.intellij.util.xmlb.annotations.Attribute;
import org.jetbrains.idea.devkit.DevkitJavaTestsUtil;
import org.junit.jupiter.api.Test;

import java.util.stream.Stream;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaModuleCodeInsightFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestDataPath("$CONTENT_ROOT/testData/navigation/structure")
@TestApplication
public class PluginDescriptorStructureTest {
  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture =
    javaModuleCodeInsightFixture(PathManager.getHomePath() + DevkitJavaTestsUtil.TESTDATA_PATH + "navigation/structure", true, moduleBuilder -> {
      moduleBuilder.addLibrary("platform-util", PathUtil.getJarPathForClass(Attribute.class));
      moduleBuilder.addLibrary("platform-ide", PathUtil.getJarPathForClass(JBList.class));
      moduleBuilder.addLibrary("platform-ide-core", PathUtil.getJarPathForClass(Configurable.class));
    });

  @Test
  public void testPluginDescriptorStructure() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addClass("""
                         package a.b;

                         import com.intellij.util.xmlb.annotations.Attribute;

                         public class MockServiceDescriptor {
                           @Attribute("serviceImplementation")
                           public String serviceImplementation;
                         }""");

    VirtualFile file = myFixture.copyFileToProject("plugin.xml");
    EdtTestUtil.runInEdtAndWait(() -> myFixture.openFileInEditor(file));

    StructureViewComponentTestUtil.testStructureView(myFixture, component -> {
      TreeElementWrapper root = (TreeElementWrapper)TreeUtil.getUserObject(component.getTree().getModel().getRoot());
      TreeElement[] topLevelNodes = root.getValue().getChildren();
      assertEquals(14, topLevelNodes.length);

      String[] expectedTopLevelNames = new String[]{"ID", "Name", "Version", "Vendor", "Description", "Change Notes",
        "Depends", "Depends", "IDEA Version", "Module", "Extensions", "Extension Points", "Application Components", "Actions"};
      String[] actualTopLevelNames = Stream.of(topLevelNodes)
        .map(treeElement -> treeElement.getPresentation().getPresentableText())
        .toArray(String[]::new);
      assertArrayEquals(expectedTopLevelNames, actualTopLevelNames);

      String[] expectedTopLevelLocations = new String[]{"plugin.id", "MyPlugin", "1.0", "YourCompany", null, null,
        "com.intellij.java-i18n", "com.intellij.javaee [optional]", "125.5 - 130.0", "myModule", "plugin.id", "plugin.id", null, null};
      String[] actualTopLevelLocations = Stream.of(topLevelNodes)
        .map(treeElement -> treeElement.getPresentation().getLocationString())
        .toArray(String[]::new);
      assertArrayEquals(expectedTopLevelLocations, actualTopLevelLocations);

      TreeElement[] extensionNodes = topLevelNodes[10].getChildren();
      assertEquals(5, extensionNodes.length);
      String[] expectedExtensionNames = new String[]{"Tool Window", "Project Configurable", "File Editor Provider",
        "Mock Application Service", "DOM | Extender"};
      String[] actualExtensionNames = Stream.of(extensionNodes)
        .map(treeElement -> treeElement.getPresentation().getPresentableText())
        .toArray(String[]::new);
      assertArrayEquals(expectedExtensionNames, actualExtensionNames);

      String[] expectedExtensionLocations = new String[]{"someToolWindow", "SomeConfigurable", "SomeFileEditorProvider",
        "SomeApplicationService", "DomExtenderId"};
      String[] actualExtensionLocations = Stream.of(extensionNodes)
        .map(treeElement -> treeElement.getPresentation().getLocationString())
        .toArray(String[]::new);
      assertArrayEquals(expectedExtensionLocations, actualExtensionLocations);

      TreeElement[] epNodes = topLevelNodes[11].getChildren();
      assertEquals(6, epNodes.length);

      String[] expectedEpNames = new String[]{"someExtensionPoint", "toolWindow", "projectConfigurable", "fileEditorProvider",
        "mockApplicationService", "dom.extender"};
      String[] actualEpNames = Stream.of(epNodes)
        .map(treeElement -> treeElement.getPresentation().getPresentableText())
        .toArray(String[]::new);
      assertArrayEquals(expectedEpNames, actualEpNames);

      String[] expectedEpLocations = new String[]{"MyExtensionPointClass", "ToolWindowEP", "ConfigurableEP",
        "FileEditorProvider", "MockServiceDescriptor", "DomExtenderEP"};
      String[] actualEpLocations = Stream.of(epNodes)
        .map(treeElement -> treeElement.getPresentation().getLocationString())
        .toArray(String[]::new);
      assertArrayEquals(expectedEpLocations, actualEpLocations);

      TreeElement applicationComponentNode = assertThat(topLevelNodes[12].getChildren()).singleElement().actual();
      assertEquals("Component", applicationComponentNode.getPresentation().getPresentableText());
      assertEquals("SomeApplicationComponentImplementation", applicationComponentNode.getPresentation().getLocationString());

      assertEquals(2, applicationComponentNode.getChildren().length);
      TreeElement interfaceClass = applicationComponentNode.getChildren()[0];
      assertEquals("Interface Class", interfaceClass.getPresentation().getPresentableText());
      assertEquals("com.jetbrains.test.SomeApplicationComponentInterface", interfaceClass.getPresentation().getLocationString());
      TreeElement implementationClass = applicationComponentNode.getChildren()[1];
      assertEquals("Implementation Class", implementationClass.getPresentation().getPresentableText());
      assertEquals("com.jetbrains.test.SomeApplicationComponentImplementation", implementationClass.getPresentation().getLocationString());

      TreeElement[] actionNodes = topLevelNodes[13].getChildren();
      assertEquals(2, actionNodes.length);
      TreeElement groupNode = actionNodes[0];
      assertEquals("Group", groupNode.getPresentation().getPresentableText());
      assertEquals("MyPlugin.MyGroup", groupNode.getPresentation().getLocationString());
      assertEquals("SomeAction2Class", actionNodes[1].getPresentation().getPresentableText());
      assertEquals("SomeAction2Class", actionNodes[1].getPresentation().getLocationString());

      TreeElement[] inGroupNodes = groupNode.getChildren();
      assertEquals(2, inGroupNodes.length);
      assertEquals("SomeAction1", inGroupNodes[0].getPresentation().getPresentableText());
      assertEquals("SomeAction1Class", inGroupNodes[0].getPresentation().getLocationString());
      assertEquals(AllIcons.Actions.Back, inGroupNodes[0].getPresentation().getIcon(false));
      assertEquals("Add To Group", inGroupNodes[1].getPresentation().getPresentableText());
      assertEquals("MainMenu", inGroupNodes[1].getPresentation().getLocationString());
    });
  }
}
