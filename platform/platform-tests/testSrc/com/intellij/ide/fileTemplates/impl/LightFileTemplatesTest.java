// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.fileTemplates.impl;

import com.intellij.diagnostic.PluginException;
import com.intellij.ide.fileTemplates.FileTemplate;
import com.intellij.ide.fileTemplates.FileTemplateManager;
import com.intellij.ide.fileTemplates.FileTemplatesScheme;
import com.intellij.ide.fileTemplates.InternalTemplateBean;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.idea.TestFor;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.DefaultLogger;
import com.intellij.openapi.extensions.DefaultPluginDescriptor;
import com.intellij.openapi.extensions.ExtensionPoint;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.io.PathKt;
import org.jdom.Element;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.intellij.testFramework.TestLoggerKt.assertErrorLogged;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Dmitry Avdeev
 */
@TestApplication
public class LightFileTemplatesTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  private static final String TEST_TEMPLATE_TXT = "testTemplate.txt";
  private static final String HI_THERE = "hi there";

  @Test
  public void testSchemas() {
    assertEquals(FileTemplatesScheme.DEFAULT, templateManager().getCurrentScheme());

    FileTemplate template = templateManager().getTemplate(TEST_TEMPLATE_TXT);
    assertEquals(HI_THERE, template.getText());
    String newText = "good bye";
    template.setText(newText);
    assertEquals(newText, templateManager().getTemplate(TEST_TEMPLATE_TXT).getText());

    templateManager().setCurrentScheme(templateManager().getProjectScheme());
    assertEquals(HI_THERE, templateManager().getTemplate(TEST_TEMPLATE_TXT).getText());

    templateManager().setCurrentScheme(FileTemplatesScheme.DEFAULT);
    assertEquals(newText, templateManager().getTemplate(TEST_TEMPLATE_TXT).getText());
  }

  @Test
  public void testDefaultProject() {
    Project defaultProject = ProjectManager.getInstance().getDefaultProject();
    assertNull(FileTemplateManager.getInstance(defaultProject).getProjectScheme());
  }

  @Test
  public void testConfigurable() {
    EdtTestUtil.runInEdtAndWait(() -> {
      AllFileTemplatesConfigurable configurable = new AllFileTemplatesConfigurable(projectFixture.get());
      try {
        configurable.createComponent();
        configurable.reset();
      }
      finally {
        configurable.disposeUIResources();
      }
    });
  }

  @Test
  public void testSaveFileAsTemplate() {
    EdtTestUtil.runInEdtAndWait(() -> {
      AllFileTemplatesConfigurable configurable = new AllFileTemplatesConfigurable(projectFixture.get());
      try {
        configurable.createComponent();
        configurable.reset();
        FileTemplate template = configurable.createTemplate("foo", "bar", "hey", false);
        assertTrue(configurable.isModified());
        List<FileTemplate> templates = configurable.getTabs()[0].getTemplates();
        assertTrue(templates.contains(template));
        configurable.changeScheme(templateManager().getProjectScheme());
        assertTrue(configurable.isModified());
//      assertEquals(templates.length, configurable.getTabs()[0].getTemplates().length);
//      assertTrue(ArrayUtil.contains(template, configurable.getTabs()[0].getTemplates()));
      }
      finally {
        configurable.disposeUIResources();
      }
    });
  }

  @Test
  public void testPreserveCustomTemplates(TestInfo testInfo, @TestDisposable Disposable disposable) throws Exception {
    templateManager().addTemplate("foo", "txt");
    templateManager().setTemplates(FileTemplateManager.DEFAULT_TEMPLATES_CATEGORY, Arrays.asList(templateManager().getAllTemplates()));
    assertNotNull(templateManager().getTemplate("foo.txt"));

    Path tempDir = Files.createTempDirectory(getClass().getSimpleName() + '_' + PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true) + '_');
    try {
      Project project = PlatformTestUtil.loadAndOpenProject(tempDir, disposable);
      assertNotNull(project);
      assertNotNull(FileTemplateManager.getInstance(project).getTemplate("foo.txt"));
    }
    finally {
      NioFiles.deleteRecursively(tempDir);
    }
  }

  @Test
  public void testSurviveOnProjectReopen(@TestDisposable Disposable disposable) throws Exception {
    Path foo = Files.createTempDirectory("surviveOnProjectReopen");
    Project project = PlatformTestUtil.loadAndOpenProject(foo, disposable);
    Disposer.register(disposable, () -> PathKt.delete(foo));
    String newText = "good bye";
    try {
      FileTemplateManager manager = FileTemplateManager.getInstance(project);
      manager.setCurrentScheme(manager.getProjectScheme());
      FileTemplate template = manager.getTemplate(TEST_TEMPLATE_TXT);
      assertEquals(HI_THERE, template.getText());
      template.setText(newText);
      assertThat(manager.getTemplate(TEST_TEMPLATE_TXT).getText()).isEqualTo(newText);
      manager.saveAllTemplates();
      PlatformTestUtil.saveProject(project, true);
    }
    finally {
      PlatformTestUtil.forceCloseProjectWithoutSaving(project);
    }

    Project reloaded = PlatformTestUtil.loadAndOpenProject(foo, disposable);
    FileTemplateManager manager = FileTemplateManager.getInstance(reloaded);
    assertThat(manager.getCurrentScheme()).isEqualTo(manager.getProjectScheme());
    //manager.setCurrentScheme(FileTemplatesScheme.DEFAULT);
    //manager.setCurrentScheme(manager.getProjectScheme()); // enforce reloading
    assertThat(manager.getTemplate(TEST_TEMPLATE_TXT).getText()).isEqualTo(newText);
  }

  @Test
  public void testAddRemoveShared(TestInfo testInfo, @TestDisposable Disposable disposable) throws Exception {
    Path tempDir = Files.createTempDirectory(getClass().getSimpleName() + '_' + PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true) + '_');
    try {
      Project project = PlatformTestUtil.loadAndOpenProject(tempDir, disposable);
      assertThat(project).isNotNull();
      FileTemplateManager manager = FileTemplateManager.getInstance(project);
      manager.setCurrentScheme(manager.getProjectScheme());
      manager.saveAllTemplates();

      FileTemplateSettings settings = project.getService(FileTemplateSettings.class);
      FTManager ftManager = settings.getDefaultTemplatesManager();
      Path root = ftManager.getConfigRoot();
      Files.createDirectories(root);
      Path file = root.resolve("Foo.java");
      assertTrue(file.toFile().createNewFile());
      manager.saveAllTemplates();
      assertThat(file).isRegularFile();

      /*
      FileTemplate template = manager.addTemplate("Foo", "java");
      // now remove it via "remove template" call
      manager.removeTemplate(template);
      manager.saveAllTemplates();
      assertFalse(file.exists());
      */

      // check "setTemplates" call
      FileTemplateBase templateBase = (FileTemplateBase)manager.addTemplate("Foo", "java");
      List<FileTemplate> templates = new ArrayList<>(ftManager.getAllTemplates(true));
      assertTrue(templates.contains(templateBase));
      ftManager.saveTemplates();
      assertThat(file).isRegularFile();

      templates.remove(templateBase);
      manager.setTemplates(FileTemplateManager.DEFAULT_TEMPLATES_CATEGORY, templates);
      assertThat(file).doesNotExist();
    }
    finally {
      NioFiles.deleteRecursively(tempDir);
    }
  }

  @Test
  public void testRemoveTemplate() {
    FileTemplate[] before = templateManager().getAllTemplates();
    try {
      FileTemplate template = templateManager().getTemplate(TEST_TEMPLATE_TXT);
      templateManager().removeTemplate(template);
      assertNull(templateManager().getTemplate(TEST_TEMPLATE_TXT));
      templateManager().setCurrentScheme(templateManager().getProjectScheme());
      assertNotNull(templateManager().getTemplate(TEST_TEMPLATE_TXT));
      templateManager().setCurrentScheme(FileTemplatesScheme.DEFAULT);
      assertNull(templateManager().getTemplate(TEST_TEMPLATE_TXT));
    }
    finally {
      templateManager().setTemplates(FileTemplateManager.DEFAULT_TEMPLATES_CATEGORY, Arrays.asList(before));
      templateManager().setCurrentScheme(templateManager().getProjectScheme());
      templateManager().setTemplates(FileTemplateManager.DEFAULT_TEMPLATES_CATEGORY, Arrays.asList(before));
    }
  }

  @Test
  public void testSaveReformatCode() {
    FileTemplate template = templateManager().getTemplate(TEST_TEMPLATE_TXT);
    assertTrue(template.isReformatCode());
    template.setReformatCode(false);

    FileTemplateSettings settings = ApplicationManager.getApplication().getService(ExportableFileTemplateSettings.class);
    Element state = settings.getState();
    assertNotNull(state);
    Element element = state.getChildren().get(0).getChildren().get(0);
    assertEquals("<template name=\"testTemplate.txt\" reformat=\"false\" live-template-enabled=\"false\" enabled=\"true\" />", JDOMUtil
      .writeElement(element));
  }

  @Test
  public void testDoNotSaveDefaults() {
    assertFalse(((FileTemplateBase)templateManager().getTemplate(TEST_TEMPLATE_TXT)).isLiveTemplateEnabledByDefault());
    FileTemplateBase template = (FileTemplateBase)templateManager().getTemplate("templateWithLiveTemplate.txt");
    assertTrue(template.isLiveTemplateEnabledByDefault());
    FileTemplateSettings settings = ApplicationManager.getApplication().getService(ExportableFileTemplateSettings.class);
    assertEquals(0, settings.getState().getContentSize());
    template.setLiveTemplateEnabled(false);
    Element state = settings.getState();
    assertNotNull(state);
    template.setLiveTemplateEnabled(true);
    assertEquals(0, settings.getState().getContentSize());
  }

  @Test
  public void testInternalTemplatePlugin(@TestDisposable Disposable disposable) {
    DefaultLogger.disableStderrDumping(disposable);
    ExtensionPoint<InternalTemplateBean> point = InternalTemplateBean.EP_NAME.getPoint();
    InternalTemplateBean bean = new InternalTemplateBean();
    bean.name = "Unknown";
    point.registerExtension(bean, new DefaultPluginDescriptor("testInternalTemplatePlugin"), disposable);
    Throwable e = assertErrorLogged(Throwable.class, () -> templateManager().getInternalTemplates());
    assertThat(e.getMessage()).isEqualTo("Template not found: Unknown [Plugin: testInternalTemplatePlugin]");
    assertThat(((PluginException)e).getPluginId().getIdString()).isEqualTo("testInternalTemplatePlugin");
  }

  public void _testMultiFile() {
    FileTemplate template = templateManager().addTemplate("foo", "txt");
    CustomFileTemplate child =
      (CustomFileTemplate)templateManager().addTemplate("foo.txt" + FileTemplateBase.TEMPLATE_CHILDREN_SUFFIX + "1", "txt");
    template.setChildren(new FileTemplate[]{child});
    templateManager().saveAllTemplates();
    FTManager ftManager = ProjectManager.getInstance().getDefaultProject().getService(FileTemplateSettings.class).getDefaultTemplatesManager();
    ftManager.getTemplates().clear();
    ftManager.loadCustomizedContent();
    FileTemplateBase loaded = ftManager.getTemplate("foo.txt");
    assertNotNull(loaded);
    assertEquals(1, loaded.getChildren().length);
    FileTemplateBase t = ftManager.getTemplate(child.getQualifiedName());
    assertNotNull(t);
  }

  @Test
  public void testMultiFileSettings() {
    FileTemplate template = templateManager().getTemplate(TEST_TEMPLATE_TXT);
    CustomFileTemplate child = new CustomFileTemplate("child", "txt");
    child.setFileName("child");
    template.setChildren(new FileTemplate[]{child});
    FileTemplateSettings settings = ApplicationManager.getApplication().getService(ExportableFileTemplateSettings.class);
    Element state = settings.getState();
    assertNotNull(state);
    Element element = state.getChildren().get(0).getChildren().get(0);
    assertEquals("""
                   <template name="testTemplate.txt" reformat="true" live-template-enabled="false" enabled="true">
                     <template name="child.txt" file-name="child" reformat="true" live-template-enabled="false" />
                   </template>""", JDOMUtil.writeElement(element));
  }

  @TestFor(issues = "IJPL-155675")
  @Test
  public void testLoadWithChildren(TestInfo testInfo) throws IOException {
    Path tempDir = Files.createTempDirectory(getClass().getSimpleName() + '_' + PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true) + '_');
    final String templateName = "My Text Template";
    try {
      CustomFileTemplate template = new CustomFileTemplate(templateName, "txt");
      template.setFileName(templateName + "." + template.getExtension());
      FileUtil.writeToFile(tempDir.resolve(template.getFileName()).toFile(), "aaaaa");

      CustomFileTemplate childTemplate = new CustomFileTemplate(template.getChildName(0), ".props");
      childTemplate.setFileName(childTemplate.getName() + "." + childTemplate.getExtension());
      FileUtil.writeToFile(tempDir.resolve(childTemplate.getFileName()).toFile(), "bbb=ccc");


      FTManager ftManager = new FTManager("My tests", tempDir);
      ftManager.loadCustomizedContent();
      FileTemplateBase loadedTemplate = ftManager.getTemplate(template.getFileName());
      assertNotNull(loadedTemplate);
      assertEquals(1, loadedTemplate.getChildren().length, "Should have exactly one child");
    }
    finally {
      NioFiles.deleteRecursively(tempDir);
    }
  }

  private static FileTemplateManagerImpl templateManager() {
    return FileTemplateManagerImpl.getInstanceImpl(projectFixture.get());
  }

  @BeforeEach
  void setUp() {
    FileTemplate template = templateManager().getTemplate(TEST_TEMPLATE_TXT);
    ((BundledFileTemplate)template).revertToDefaults();
  }

  @AfterEach
  void tearDown() {
    templateManager().setCurrentScheme(FileTemplatesScheme.DEFAULT);
    PropertiesComponent.getInstance().unsetValue("FileTemplates.SelectedTemplate");
  }
}
