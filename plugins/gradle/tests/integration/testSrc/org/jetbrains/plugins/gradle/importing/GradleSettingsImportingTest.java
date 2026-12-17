// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing;

import com.intellij.codeInspection.ex.InspectionProfileImpl;
import com.intellij.execution.BeforeRunTask;
import com.intellij.execution.RunManager;
import com.intellij.execution.RunManagerEx;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.application.ApplicationConfiguration;
import com.intellij.execution.application.JavaApplicationRunConfigurationImporter;
import com.intellij.execution.configurations.ConfigurationFactory;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.configurations.UnknownConfigurationType;
import com.intellij.execution.jar.JarApplicationConfiguration;
import com.intellij.execution.jar.JarApplicationRunConfigurationImporter;
import com.intellij.facet.Facet;
import com.intellij.facet.FacetManager;
import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource;
import com.intellij.gradle.testFramework.annotations.TargetVersions;
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture;
import com.intellij.ide.impl.ProjectUtil;
import com.intellij.openapi.application.Application;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.externalSystem.model.execution.ExternalSystemTaskExecutionSettings;
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemBeforeRunTask;
import com.intellij.openapi.externalSystem.service.project.IdeModifiableModelsProvider;
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager;
import com.intellij.openapi.externalSystem.service.project.manage.ExternalProjectsManagerImpl;
import com.intellij.openapi.externalSystem.service.project.manage.ExternalSystemTaskActivator;
import com.intellij.openapi.externalSystem.service.project.manage.SourceFolderManager;
import com.intellij.openapi.externalSystem.service.project.manage.SourceFolderManagerImpl;
import com.intellij.openapi.externalSystem.service.project.settings.FacetConfigurationImporter;
import com.intellij.openapi.externalSystem.service.project.settings.RunConfigurationImporter;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModifiableRootModel;
import com.intellij.openapi.roots.SourceFolder;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.encoding.EncodingProjectManager;
import com.intellij.openapi.vfs.encoding.EncodingProjectManagerImpl;
import com.intellij.platform.externalSystem.testFramework.service.execution.ExternalSystemTestUnknownSdkResolver;
import com.intellij.profile.codeInspection.InspectionProfileManager;
import com.intellij.testFramework.ExtensionTestUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.testFramework.roots.ui.configuration.TestUnknownSdkResolver;
import org.intellij.lang.annotations.Language;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Unmodifiable;
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings;
import org.jetbrains.plugins.gradle.settings.GradleSettings;
import org.jetbrains.plugins.gradle.settings.TestRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.intellij.gradle.testFramework.importing.GradleImportingFixtures.gradleImportingFixture;
import static com.intellij.gradle.testFramework.importing.GradleImportingTestFixture.assertContain;
import static com.intellij.gradle.testFramework.importing.TestGradleBuildScriptBuilder.extPluginVersionIsAtLeast;
import static org.assertj.core.api.Assertions.assertThat;
import static org.jetbrains.plugins.gradle.importing.GradleSettingsImportingFixtures.gradleSettingsImportingFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Created by Nikita.Skvortsov
 */
@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
public class GradleSettingsImportingTest {

  private final TestFixture<GradleImportingTestFixture> importingFixture;
  private final TestFixture<GradleSettingsImportingTestFixture> settingsFixture;

  public GradleSettingsImportingTest(String gradleVersion) {
    importingFixture = gradleImportingFixture(gradleVersion, GradleSettingsImportingTestFixture.IMPORTING_OPTIONS);
    settingsFixture = gradleSettingsImportingFixture(importingFixture);
  }

  @Test
  public void testInspectionSettingsImport() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleSettingsImportingTestFixture importingSettings = settingsFixture.get();
    importing.importProject(
      importingSettings.withGradleIdeaExtPlugin(
        """
          import org.jetbrains.gradle.ext.*
          idea {
            project.settings {
              inspections {
                myInspection { enabled = false }
              }
            }
          }""")
    );

    final InspectionProfileImpl profile = InspectionProfileManager.getInstance(importing.getProject()).getCurrentProfile();
    assertEquals("Gradle Imported", profile.getName());
  }

  @Test
  public void testApplicationRunConfigurationSettingsImport() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    JavaApplicationRunConfigurationImporter appConfigImporter = new JavaApplicationRunConfigurationImporter();
    maskRunImporter(appConfigImporter);

    importing.createSettingsFile("rootProject.name = 'moduleName'");
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withGradleIdeaExtPluginIfCan()
        .addPostfix(
          """
            import org.jetbrains.gradle.ext.*
            idea {
              project.settings {
                runConfigurations {
                   app1(Application) {
                       mainClass = 'my.app.Class'
                       jvmArgs =   '-Xmx1g'
                       moduleName = 'moduleName'
                       alternativeJrePath = 'myAltJrePath'
                   }
                   app2(Application) {
                       mainClass = 'my.app.Class2'
                       moduleName = 'moduleName'
                   }
                }
              }
            }"""
        ).generate());

    final RunManager runManager = RunManager.getInstance(importing.getProject());
    final RunnerAndConfigurationSettings app1Template = runManager.findConfigurationByName("app1");
    final RunnerAndConfigurationSettings app2Template = runManager.findConfigurationByName("app2");
    assertNotNull(app1Template);
    assertNotNull(app2Template);
    final ApplicationConfiguration app1 = assertInstanceOf(ApplicationConfiguration.class, app1Template.getConfiguration());
    final ApplicationConfiguration app2 = assertInstanceOf(ApplicationConfiguration.class, app2Template.getConfiguration());

    assertEquals("my.app.Class", app1.getMainClassName());
    assertEquals("my.app.Class2", app2.getMainClassName());
    assertEquals("-Xmx1g", app1.getVMParameters());
    assertEquals("myAltJrePath", app1.getAlternativeJrePath());
    assertTrue(app1.isAlternativeJrePathEnabled());
    assertNull(app2.getVMParameters());
    assertNull(app2.getAlternativeJrePath());
    assertFalse(app2.isAlternativeJrePathEnabled());
  }

  @Test
  // IDEA-391836
  public void testRunConfigurationModuleWithDotIsResolvedFromLegacyDottedName() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    JavaApplicationRunConfigurationImporter appConfigImporter = new JavaApplicationRunConfigurationImporter();
    maskRunImporter(appConfigImporter);

    importing.createSettingsFile("""
                         rootProject.name = 'project'
                         include 'sub.project'""");
    importing.createProjectSubFile("sub.project/build.gradle", "apply plugin: 'java'");
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withGradleIdeaExtPluginIfCan()
        .addPostfix(
          """
            import org.jetbrains.gradle.ext.*
            idea {
              project.settings {
                runConfigurations {
                   app(Application) {
                       mainClass = 'my.app.Class'
                       moduleName = 'project.sub.project.main'
                   }
                }
              }
            }""")
        .generate());

    // The escaped module actually exists, the legacy dotted name does not.
    assertNotNull(importing.getModule("project.sub_project.main"));

    final RunManager runManager = RunManager.getInstance(importing.getProject());
    final RunnerAndConfigurationSettings appSettings = runManager.findConfigurationByName("app");
    assertNotNull(appSettings);
    final ApplicationConfiguration app = assertInstanceOf(ApplicationConfiguration.class, appSettings.getConfiguration());
    Module module = app.getConfigurationModule().getModule();
    assertNotNull(module, "Module should be resolved from the legacy dotted name");
    assertEquals("project.sub_project.main", module.getName());
  }

  @Test
  public void testGradleRunConfigurationSettingsImport() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    TestRunConfigurationImporter testExtension = new TestRunConfigurationImporter("gradle");
    maskRunImporter(testExtension);

    importing.createSettingsFile("rootProject.name = 'moduleName'");
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withGradleIdeaExtPluginIfCan()
        .addPostfix(
          "import org.jetbrains.gradle.ext.*",
          "idea.project.settings {",
          "  runConfigurations {",
          "    gr1(Gradle) {",
          "      project = rootProject",
          "      taskNames = [':cleanTest', ':test']",
          "      envs = ['env_key':'env_val']",
          "      jvmArgs = '-DvmKey=vmVal'",
          "      scriptParameters = '-PscriptParam'",
          "    }",
          "  }",
          "}"
        ).generate());


    final Map<String, Map<String, Object>> configs = testExtension.getConfigs();

    assertContain(new ArrayList<>(configs.keySet()), "gr1");
    Map<String, Object> gradleSettings = configs.get("gr1");

    assertEquals(importing.getProjectRoot().getPath(), ((String)gradleSettings.get("projectPath")).replace('\\', '/'));
    assertTrue(((List<?>)gradleSettings.get("taskNames")).contains(":cleanTest"));
    assertEquals("-DvmKey=vmVal", gradleSettings.get("jvmArgs"));
    assertTrue(((Map<?, ?>)gradleSettings.get("envs")).containsKey("env_key"));
  }

  private void maskRunImporter(@NotNull RunConfigurationImporter testExtension) {
    GradleImportingTestFixture importing = importingFixture.get();
    ExtensionTestUtil.maskExtensions(RunConfigurationImporter.EP_NAME, Collections.singletonList(testExtension), importing.getTestRootDisposable());
  }

  @Test
  public void testDefaultRCSettingsImport() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleSettingsImportingTestFixture importingSettings = settingsFixture.get();
    RunConfigurationImporter appcConfigImporter = new JavaApplicationRunConfigurationImporter();
    maskRunImporter(appcConfigImporter);

    importing.importProject(
      importingSettings.withGradleIdeaExtPlugin(
        """
          import org.jetbrains.gradle.ext.*
          idea {
            project.settings {
              runConfigurations {
                 defaults(Application) {
                     jvmArgs = '-DmyKey=myVal'
                 }
              }
            }
          }""")
    );

    final RunManager runManager = RunManager.getInstance(importing.getProject());
    final RunnerAndConfigurationSettings template = runManager.getConfigurationTemplate(appcConfigImporter.getConfigurationFactory());
    final String parameters = ((ApplicationConfiguration)template.getConfiguration()).getVMParameters();

    assertNotNull(parameters);
    assertTrue(parameters.contains("-DmyKey=myVal"));
  }

  @Test
  public void testDefaultsAreUsedDuringImport() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleSettingsImportingTestFixture importingSettings = settingsFixture.get();
    RunConfigurationImporter appcConfigImporter = new JavaApplicationRunConfigurationImporter();
    maskRunImporter(appcConfigImporter);

    importing.createSettingsFile("rootProject.name = 'moduleName'");
    importing.importProject(
      importingSettings.withGradleIdeaExtPlugin(
        """
          import org.jetbrains.gradle.ext.*
          idea {
            project.settings {
              runConfigurations {
                 defaults(Application) {
                     jvmArgs = '-DmyKey=myVal'
                 }
                 'My Run'(Application) {
                     mainClass = 'my.app.Class'
                     moduleName = 'moduleName'
                 }
              }
            }
          }""")
    );

    final RunManager runManager = RunManager.getInstance(importing.getProject());
    final RunnerAndConfigurationSettings template = runManager.getConfigurationTemplate(appcConfigImporter.getConfigurationFactory());
    final String parameters = ((ApplicationConfiguration)template.getConfiguration()).getVMParameters();

    assertNotNull(parameters);
    assertTrue(parameters.contains("-DmyKey=myVal"));

    final ApplicationConfiguration myRun = (ApplicationConfiguration)runManager.findConfigurationByName("My Run").getConfiguration();
    assertNotNull(myRun);
    final String actualParams = myRun.getVMParameters();
    assertNotNull(actualParams);
    assertTrue(actualParams.contains("-DmyKey=myVal"));
    assertEquals("my.app.Class", myRun.getMainClassName());
  }

  @Test
  public void testBeforeRunTaskImport() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleSettingsImportingTestFixture importingSettings = settingsFixture.get();
    RunConfigurationImporter appcConfigImporter = new JavaApplicationRunConfigurationImporter();
    maskRunImporter(appcConfigImporter);

    importing.createSettingsFile("rootProject.name = 'moduleName'");
    importing.importProject(
      importingSettings.withGradleIdeaExtPlugin(
        """
          import org.jetbrains.gradle.ext.*
          idea {
            project.settings {
              runConfigurations {
                 'My Run'(Application) {
                     mainClass = 'my.app.Class'
                     moduleName = 'moduleName'
                     beforeRun {
                         gradle(GradleTask) { task = tasks['projects'] }
                     }
                 }
              }
            }
          }""")
    );

    final RunManagerEx runManager = RunManagerEx.getInstanceEx(importing.getProject());
    final ApplicationConfiguration myRun = (ApplicationConfiguration)runManager.findConfigurationByName("My Run").getConfiguration();
    assertNotNull(myRun);

    final List<BeforeRunTask> tasks = runManager.getBeforeRunTasks(myRun);
    assertThat(tasks).hasSize(2);
    final BeforeRunTask gradleBeforeRunTask = tasks.get(1);
    assertInstanceOf(ExternalSystemBeforeRunTask.class, gradleBeforeRunTask);
    final ExternalSystemTaskExecutionSettings settings = ((ExternalSystemBeforeRunTask)gradleBeforeRunTask).getTaskExecutionSettings();
    assertContain(settings.getTaskNames(), "projects");
    assertEquals(FileUtil.toSystemIndependentName(importing.getProjectPath()),
                 FileUtil.toSystemIndependentName(settings.getExternalProjectPath()));
  }

  @Test
  public void testJarApplicationRunConfigurationSettingsImport() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    JarApplicationRunConfigurationImporter jarAppConfigImporter = new JarApplicationRunConfigurationImporter();
    maskRunImporter(jarAppConfigImporter);

    importing.createSettingsFile("rootProject.name = 'moduleName'");
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withGradleIdeaExtPluginIfCan()
        .addPostfix(
          "import org.jetbrains.gradle.ext.*",
          "idea.project.settings {",
          "  runConfigurations {",
          "    jarApp1(JarApplication) {",
          "      jarPath            = 'my/app.jar'",
          "      jvmArgs            = '-DvmKey=vmVal'",
          "      moduleName         = 'moduleName'",
          "      alternativeJrePath = 'myAltJrePath'",
          "    }",
          "    jarApp2(JarApplication) {",
          "      jarPath =    'my/app2.jar'",
          "      moduleName = 'moduleName'",
          "    }",
          "  }",
          "}"
        ).generate());

    RunManager runManager = RunManager.getInstance(importing.getProject());
    RunnerAndConfigurationSettings jarApp1Template = runManager.findConfigurationByName("jarApp1");
    RunnerAndConfigurationSettings jarApp2Template = runManager.findConfigurationByName("jarApp2");
    assertNotNull(jarApp1Template);
    assertNotNull(jarApp2Template);
    JarApplicationConfiguration jarApp1 = assertInstanceOf(JarApplicationConfiguration.class, jarApp1Template.getConfiguration());
    JarApplicationConfiguration jarApp2 = assertInstanceOf(JarApplicationConfiguration.class, jarApp2Template.getConfiguration());

    assertEquals("my/app.jar", jarApp1.getJarPath());
    assertEquals("my/app2.jar", jarApp2.getJarPath());
    assertEquals("-DvmKey=vmVal", jarApp1.getVMParameters());
    assertEquals("myAltJrePath", jarApp1.getAlternativeJrePath());
    assertThat(jarApp2.getVMParameters()).isNullOrEmpty();
    assertTrue(jarApp1.isAlternativeJrePathEnabled());
    assertThat(jarApp2.getAlternativeJrePath()).isNullOrEmpty();
    assertThat(jarApp2.getVMParameters()).isNullOrEmpty();
    assertThat(jarApp2.getAlternativeJrePath()).isNullOrEmpty();
    assertFalse(jarApp2.isAlternativeJrePathEnabled());
  }

  @Test
  public void testJarApplicationBeforeRunGradleTaskImport() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleSettingsImportingTestFixture importingSettings = settingsFixture.get();
    RunConfigurationImporter jarAppConfigImporter = new JarApplicationRunConfigurationImporter();
    maskRunImporter(jarAppConfigImporter);

    importing.createSettingsFile("rootProject.name = 'moduleName'");
    importing.importProject(
      importingSettings.withGradleIdeaExtPlugin(
        """
          import org.jetbrains.gradle.ext.*
          idea.project.settings {
            runConfigurations {
              'jarApp'(JarApplication) {
                beforeRun {
                  'gradleTask'(GradleTask) {
                    task = tasks['projects']
                  }
                }
              }
            }
          }"""
      )
    );

    RunManagerEx runManager = RunManagerEx.getInstanceEx(importing.getProject());
    RunConfiguration jarApp = runManager.findConfigurationByName("jarApp").getConfiguration();
    assertNotNull(jarApp);

    List<BeforeRunTask> tasks = runManager.getBeforeRunTasks(jarApp);
    assertThat(tasks).hasSize(1);
    BeforeRunTask gradleBeforeRunTask = tasks.get(0);
    assertInstanceOf(ExternalSystemBeforeRunTask.class, gradleBeforeRunTask);
    ExternalSystemTaskExecutionSettings settings = ((ExternalSystemBeforeRunTask)gradleBeforeRunTask).getTaskExecutionSettings();
    assertContain(settings.getTaskNames(), "projects");
    assertEquals(FileUtil.toSystemIndependentName(importing.getProjectPath()),
                 FileUtil.toSystemIndependentName(settings.getExternalProjectPath()));
  }

  @Test
  public void testFacetSettingsImport() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleSettingsImportingTestFixture importingSettings = settingsFixture.get();
    TestFacetConfigurationImporter testExtension = new TestFacetConfigurationImporter("spring");
    ExtensionTestUtil
      .maskExtensions(FacetConfigurationImporter.EP_NAME, Collections.<FacetConfigurationImporter>singletonList(testExtension),
                      importing.getTestRootDisposable());
    importing.importProject(
      importingSettings.withGradleIdeaExtPlugin(
        """
          import org.jetbrains.gradle.ext.*
          idea {
            module.settings {
              facets {
                 spring(SpringFacet) {
                   contexts {
                      myParent {
                        file = 'parent_ctx.xml'
                      }
                      myChild {
                        file = 'child_ctx.xml'
                        parent = 'myParent'            }
                   }
                 }
              }
            }
          }""")
    );

    final Map<String, Map<String, Object>> facetConfigs = testExtension.getConfigs();

    assertContain(new ArrayList<>(facetConfigs.keySet()), "spring");
    List<Map<String, Object>> springCtxConfigs = (List<Map<String, Object>>)facetConfigs.get("spring").get("contexts");

    assertContain(springCtxConfigs.stream().map((Map m) -> m.get("name")).collect(Collectors.toList()), "myParent", "myChild");

    Map<String, Object> parentSettings = springCtxConfigs.stream()
      .filter((Map m) -> m.get("name").equals("myParent"))
      .findFirst()
      .get();
    Map<String, Object> childSettings = springCtxConfigs.stream()
      .filter((Map m) -> m.get("name").equals("myChild"))
      .findFirst()
      .get();

    assertEquals("parent_ctx.xml", parentSettings.get("file"));
    assertEquals("child_ctx.xml", childSettings.get("file"));
    assertEquals("myParent", childSettings.get("parent"));
  }

  @Test
  public void testTaskTriggersImport() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleSettingsImportingTestFixture importingSettings = settingsFixture.get();
    importing.importProject(
      importingSettings.withGradleIdeaExtPlugin(
        """
          import org.jetbrains.gradle.ext.*
          idea {
            project.settings {
              taskTriggers {
                beforeSync tasks.getByName('projects'), tasks.getByName('tasks')
              }
            }
          }""")
    );

    final List<ExternalProjectsManagerImpl.ExternalProjectsStateProvider.TasksActivation> activations =
      ExternalProjectsManagerImpl.getInstance(importing.getProject()).getStateProvider().getAllTasksActivation();

    assertThat(activations).hasSize(1);

    final ExternalProjectsManagerImpl.ExternalProjectsStateProvider.TasksActivation activation = activations.get(0);
    assertEquals(GradleSettings.getInstance(importing.getProject()).getLinkedProjectsSettings().iterator().next().getExternalProjectPath(),
                 activation.projectPath);
    final List<String> beforeSyncTasks = activation.state.getTasks(ExternalSystemTaskActivator.Phase.BEFORE_SYNC);

    if (extPluginVersionIsAtLeast("0.5")) {
      assertContain(beforeSyncTasks, "projects", "tasks");
    }
    else {
      assertContain(beforeSyncTasks, ":projects", ":tasks");
    }
  }

  @Test
  // The idea ext plugin uses API that was deprecated in Gradle 6.0.
  @TargetVersions("!6.0.x")
  public void testIdeaPostProcessingHook() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    File testOutputFile = new File(importing.getProjectPath(), "test_output.txt");
    assertThat(testOutputFile).doesNotExist();

    importing.importProject(
      importing.createBuildScriptBuilder()
        .withGradleIdeaExtPlugin()
        .addPostfix("""
                      import org.jetbrains.gradle.ext.*
                      idea {
                        project.settings {
                          withIDEADir { File dir ->
                              def f = file("test_output.txt")
                              f.createNewFile()
                              f.text = "Expected file content\\nFiles: ${dir.listFiles().collect { it.name }.sort()}"
                          } \s
                        }
                      }""")
        .generate()
    );
    final List<ExternalProjectsManagerImpl.ExternalProjectsStateProvider.TasksActivation> activations =
      ExternalProjectsManagerImpl.getInstance(importing.getProject()).getStateProvider().getAllTasksActivation();

    assertThat(activations)
      .extracting("projectPath")
      .containsExactly(GradleSettings.getInstance(importing.getProject()).getLinkedProjectsSettings().iterator().next().getExternalProjectPath());

    final List<String> afterSyncTasks = activations.get(0).state.getTasks(ExternalSystemTaskActivator.Phase.AFTER_SYNC);

    assertThat(afterSyncTasks).containsExactly("processIdeaSettings");

    assertThat(testOutputFile)
      .exists()
      .hasContent("Expected file content\nFiles: [project, test.ipr, test.iws]");
  }

  @Test
  // The idea ext plugin uses API that was deprecated in Gradle 6.0.
  @TargetVersions("!6.0.x")
  public void testImportEncodingSettings() throws IOException {
    GradleImportingTestFixture importing = importingFixture.get();
    {
      importing.importProject(
        importing.createBuildScriptBuilder()
          .withGradleIdeaExtPlugin()
          .addImport("org.jetbrains.gradle.ext.EncodingConfiguration.BomPolicy")
          .addPostfix(
            "idea {",
            "  project {",
            "    settings {",
            "      encodings {",
            "        encoding = 'IBM-Thai'",
            "        bomPolicy = BomPolicy.WITH_NO_BOM",
            "        properties {",
            "          encoding = 'GB2312'",
            "          transparentNativeToAsciiConversion = true",
            "        }",
            "      }",
            "    }",
            "  }",
            "}")
          .generate());
      EncodingProjectManagerImpl encodingManager = (EncodingProjectManagerImpl)EncodingProjectManager.getInstance(importing.getProject());
      assertEquals("IBM-Thai", encodingManager.getDefaultCharset().name());
      assertEquals("GB2312", encodingManager.getDefaultCharsetForPropertiesFiles(null).name());
      assertTrue(encodingManager.isNative2AsciiForPropertiesFiles());
      assertFalse(encodingManager.shouldAddBOMForNewUtf8File());
    }
    {
      importing.importProject(
        importing.createBuildScriptBuilder()
          .withGradleIdeaExtPlugin()
          .addImport("org.jetbrains.gradle.ext.EncodingConfiguration.BomPolicy")
          .addPostfix(
            "idea {",
            "  project {",
            "    settings {",
            "      encodings {",
            "        encoding = 'UTF-8'",
            "        bomPolicy = BomPolicy.WITH_BOM",
            "        properties {",
            "          encoding = 'UTF-8'",
            "          transparentNativeToAsciiConversion = false",
            "        }",
            "      }",
            "    }",
            "  }",
            "}")
          .generate());
      EncodingProjectManagerImpl encodingManager = (EncodingProjectManagerImpl)EncodingProjectManager.getInstance(importing.getProject());
      assertEquals("UTF-8", encodingManager.getDefaultCharset().name());
      assertEquals("UTF-8", encodingManager.getDefaultCharsetForPropertiesFiles(null).name());
      assertFalse(encodingManager.isNative2AsciiForPropertiesFiles());
      assertTrue(encodingManager.shouldAddBOMForNewUtf8File());
    }
  }

  @Test
  // The idea ext plugin uses API that was deprecated in Gradle 6.0.
  @TargetVersions("!6.0.x")
  public void testImportFileEncodingSettings() throws IOException {
    GradleImportingTestFixture importing = importingFixture.get();
    VirtualFile aDir = importing.createProjectSubDir("src/main/java/a");
    VirtualFile bDir = importing.createProjectSubDir("src/main/java/b");
    VirtualFile cDir = importing.createProjectSubDir("src/main/java/c");
    VirtualFile mainDir = importing.createProjectSubDir("../sub-project/src/main/java");
    importing.createProjectSubFile("src/main/java/a/A.java");
    importing.createProjectSubFile("src/main/java/c/C.java");
    importing.createProjectSubFile("../sub-project/src/main/java/Main.java");
    {
      importing.importProject(
        importing.createBuildScriptBuilder()
          .withJavaPlugin()
          .withGradleIdeaExtPlugin()
          .addImport("org.jetbrains.gradle.ext.EncodingConfiguration.BomPolicy")
          .addPostfix(
            "sourceSets {",
            "  main.java.srcDirs += '../sub-project/src/main/java'",
            "}",
            "idea {",
            "  project {",
            "    settings {",
            "      encodings {",
            "        mapping['src/main/java/a'] = 'ISO-8859-9'",
            "        mapping['src/main/java/b'] = 'x-EUC-TW'",
            "        mapping['src/main/java/c'] = 'UTF-8'",
            "        mapping['../sub-project/src/main/java'] = 'KOI8-R'",
            "      }",
            "    }",
            "  }",
            "}")
          .generate());
      EncodingProjectManagerImpl encodingManager = (EncodingProjectManagerImpl)EncodingProjectManager.getInstance(importing.getProject());
      Map<String, String> allMappings = encodingManager.getAllMappings().entrySet().stream()
        .collect(Collectors.toMap(it -> it.getKey().getCanonicalPath(), it -> it.getValue().name()));
      assertEquals("ISO-8859-9", allMappings.get(aDir.getCanonicalPath()));
      assertEquals("x-EUC-TW", allMappings.get(bDir.getCanonicalPath()));
      assertEquals("UTF-8", allMappings.get(cDir.getCanonicalPath()));
      assertEquals("KOI8-R", allMappings.get(mainDir.getCanonicalPath()));
    }
    {
      importing.importProject(
        importing.createBuildScriptBuilder()
          .withJavaPlugin()
          .withGradleIdeaExtPlugin()
          .addImport("org.jetbrains.gradle.ext.EncodingConfiguration.BomPolicy")
          .addPostfix(
            "sourceSets {",
            "  main.java.srcDirs += '../sub-project/src/main/java'",
            "}",
            "idea {",
            "  project {",
            "    settings {",
            "      encodings {",
            "        mapping['src/main/java/a'] = '<System Default>'",
            "        mapping['src/main/java/b'] = '<System Default>'",
            "        mapping['../sub-project/src/main/java'] = '<System Default>'",
            "      }",
            "    }",
            "  }",
            "}")
          .generate());
      EncodingProjectManagerImpl encodingManager = (EncodingProjectManagerImpl)EncodingProjectManager.getInstance(importing.getProject());
      Map<String, String> allMappings = encodingManager.getAllMappings().entrySet().stream()
        .collect(Collectors.toMap(it -> it.getKey().getCanonicalPath(), it -> it.getValue().name()));
      assertNull(allMappings.get(aDir.getCanonicalPath()));
      assertNull(allMappings.get(bDir.getCanonicalPath()));
      assertEquals("UTF-8", allMappings.get(cDir.getCanonicalPath()));
      assertNull(allMappings.get(mainDir.getCanonicalPath()));
    }
  }

  @Test
  public void testActionDelegationImport() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleSettingsImportingTestFixture importingSettings = settingsFixture.get();
    importing.importProject(
      importingSettings.withGradleIdeaExtPlugin(
        """
          import org.jetbrains.gradle.ext.*
          import static org.jetbrains.gradle.ext.ActionDelegationConfig.TestRunner.*
          idea {
            project.settings {
              delegateActions {
                delegateBuildRunToGradle = true
                testRunner = CHOOSE_PER_TEST
              }
            }
          }""")
    );

    String projectPath = importing.getCurrentExternalProjectSettings().getExternalProjectPath();
    assertTrue(GradleProjectSettings.isDelegatedBuildEnabled(importing.getProject(), projectPath));
    assertEquals(TestRunner.CHOOSE_PER_TEST, GradleProjectSettings.getTestRunner(importing.getProject(), projectPath));
  }

  @Test
  public void testSavePackagePrefixAfterReOpenProject() throws IOException {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleSettingsImportingTestFixture importingSettings = settingsFixture.get();
    @Language("Groovy") String buildScript = importing.createBuildScriptBuilder().withJavaPlugin().generate();
    importing.createProjectSubFile("src/main/java/Main.java", "");
    importing.importProject(buildScript);
    Application application = ApplicationManager.getApplication();
    IdeModifiableModelsProvider modelsProvider = ProjectDataManager.getInstance().createModifiableModelsProvider(importing.getProject());
    try {
      Module module = modelsProvider.findIdeModule("project.main");
      ModifiableRootModel modifiableRootModel = modelsProvider.getModifiableRootModel(module);
      SourceFolder sourceFolder = importing.findSource(modifiableRootModel, "src/main/java");
      sourceFolder.setPackagePrefix("prefix.package.some");
      application.invokeAndWait(() -> application.runWriteAction(() -> modelsProvider.commit()));
    }
    finally {
      application.invokeAndWait(() -> modelsProvider.dispose());
    }
    importingSettings.assertSourcePackagePrefix("project.main", "src/main/java", "prefix.package.some");
    importing.importProject(buildScript);
    importingSettings.assertSourcePackagePrefix("project.main", "src/main/java", "prefix.package.some");
  }

  @Test
  public void testRemovingSourceFolderManagerMemLeaking() throws IOException {
    GradleImportingTestFixture importing = importingFixture.get();
    SourceFolderManagerImpl sourceFolderManager = (SourceFolderManagerImpl)SourceFolderManager.getInstance(importing.getProject());
    String javaSourcePath = FileUtil.toCanonicalPath(importing.getProjectRoot().getPath() + "/java");
    String javaSourceUrl = VfsUtilCore.pathToUrl(javaSourcePath);
    {
      importing.importProject(
        importing.createBuildScriptBuilder()
          .withJavaPlugin()
          .addPostfix(
            "sourceSets {",
            "  main.java.srcDirs += 'java'",
            "}")
          .generate());
      Set<String> sourceFolders = sourceFolderManager.getSourceFolders("project.main");
      assertTrue(sourceFolders.contains(javaSourceUrl));
    }
    {
      importing.importProject(
        importing.createBuildScriptBuilder()
          .withJavaPlugin()
          .generate());
      Set<String> sourceFolders = sourceFolderManager.getSourceFolders("project.main");
      assertFalse(sourceFolders.contains(javaSourceUrl));
    }
  }

  @Test
  public void testSourceFolderIsDisposedAfterProjectDisposing() throws IOException {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.importProject(importing.createBuildScriptBuilder().generate());
    TestUnknownSdkResolver.TestUnknownSdkFixMode originalFixMode = ExternalSystemTestUnknownSdkResolver.INSTANCE.getUnknownSdkFixMode();
    ExternalSystemTestUnknownSdkResolver.INSTANCE.setUnknownSdkFixMode(TestUnknownSdkResolver.TestUnknownSdkFixMode.TEST_LOCAL_FIX);
    try {
      Project project = ProjectUtil.openOrImport(importing.getProjectRoot().toNioPath());
      SourceFolderManagerImpl sourceFolderManager = (SourceFolderManagerImpl)SourceFolderManager.getInstance(project);
      try {
        assertFalse(project.isDisposed());
        assertFalse(sourceFolderManager.isDisposed());
      }
      finally {
        PlatformTestUtil.forceCloseProjectWithoutSaving(project);
      }
      assertTrue(project.isDisposed());
      assertTrue(sourceFolderManager.isDisposed());
    }
    finally {
      ExternalSystemTestUnknownSdkResolver.INSTANCE.setUnknownSdkFixMode(originalFixMode);
    }
  }

  @Test
  public void testPostponedImportPackagePrefix() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleSettingsImportingTestFixture importingSettings = settingsFixture.get();
    importing.createProjectSubFile("src/main/java/Main.java", "");
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withGradleIdeaExtPlugin()
        .withJavaPlugin()
        .withKotlinJvmPlugin()
        .addPostfix(
          "idea {",
          "  module {",
          "    settings {",
          "      packagePrefix['src/main/java'] = 'prefix.package.some'",
          "      packagePrefix['src/main/kotlin'] = 'prefix.package.other'",
          "      packagePrefix['src/test/java'] = 'prefix.package.some.test'",
          "    }",
          "  }",
          "}")
        .generate());
    importingSettings.assertSourcePackagePrefix("project.main", "src/main/java", "prefix.package.some");
    importingSettings.assertSourceNotExists("project.main", "src/main/kotlin");
    importingSettings.assertSourceNotExists("project.test", "src/test/java");
    importing.createProjectSubFile("src/main/kotlin/Main.kt", "");
    EdtTestUtil.runInEdtAndWait(() -> {
      ((SourceFolderManagerImpl)SourceFolderManager.getInstance(importing.getProject())).consumeBulkOperationsState(future -> {
        PlatformTestUtil.waitForFuture(future, 1000);
        return null;
      });
    });
    importingSettings.assertSourcePackagePrefix("project.main", "src/main/java", "prefix.package.some");
    importingSettings.assertSourcePackagePrefix("project.main", "src/main/kotlin", "prefix.package.other");
    importingSettings.assertSourceNotExists("project.test", "src/test/java");
  }

  @Test
  public void testPartialImportPackagePrefix() throws IOException {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleSettingsImportingTestFixture importingSettings = settingsFixture.get();
    importing.createProjectSubFile("src/main/java/Main.java", "");
    importing.createProjectSubFile("src/main/kotlin/Main.kt", "");
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withGradleIdeaExtPlugin()
        .withJavaPlugin()
        .withKotlinJvmPlugin()
        .addPostfix(
          "idea {",
          "  module {",
          "    settings {",
          "      packagePrefix['src/main/java'] = 'prefix.package.some'",
          "    }",
          "  }",
          "}")
        .generate());
    importingSettings.assertSourcePackagePrefix("project.main", "src/main/java", "prefix.package.some");
    importingSettings.assertSourcePackagePrefix("project.main", "src/main/kotlin", "");
  }

  @Test
  public void testImportPackagePrefixWithRemoteSourceRoot() throws IOException {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleSettingsImportingTestFixture importingSettings = settingsFixture.get();
    importing.createProjectSubFile("src/test/java/Main.java", "");
    importing.createProjectSubFile("../subproject/src/test/java/Main.java", "");
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withGradleIdeaExtPlugin()
        .withJavaPlugin()
        .addPostfix(
          "sourceSets {",
          "  test.java.srcDirs += '../subproject/src/test/java'",
          "}",
          "idea {",
          "  module {",
          "    settings {",
          "      packagePrefix['src/test/java'] = 'prefix.package.some'",
          "      packagePrefix['../subproject/src/test/java'] = 'prefix.package.other'",
          "    }",
          "  }",
          "}")
        .generate());
    importingSettings.printProjectStructure();
    importingSettings.assertSourcePackagePrefix("project.test", "src/test/java", "prefix.package.some");
    importingSettings.assertSourcePackagePrefix("project.test", "../subproject/src/test/java", "prefix.package.other");
  }

  @Test
  public void testImportPackagePrefix() throws IOException {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleSettingsImportingTestFixture importingSettings = settingsFixture.get();
    importing.createProjectSubFile("src/main/java/Main.java", "");
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withGradleIdeaExtPlugin()
        .withJavaPlugin()
        .addPostfix(
          "idea {",
          "  module {",
          "    settings {",
          "      packagePrefix['src/main/java'] = 'prefix.package.some'",
          "    }",
          "  }",
          "}")
        .generate());
    importingSettings.assertSourcePackagePrefix("project.main", "src/main/java", "prefix.package.some");
  }

  @Test
  // The idea ext plugin uses API that was deprecated in Gradle 6.0.
  @TargetVersions("!6.0.x")
  public void testChangeImportPackagePrefix() throws IOException {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleSettingsImportingTestFixture importingSettings = settingsFixture.get();
    importing.createProjectSubFile("src/main/java/Main.java", "");
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withGradleIdeaExtPlugin()
        .withJavaPlugin()
        .addPostfix(
          "idea {",
          "  module {",
          "    settings {",
          "      packagePrefix['src/main/java'] = 'prefix.package.some'",
          "    }",
          "  }",
          "}")
        .generate());
    importingSettings.assertSourcePackagePrefix("project.main", "src/main/java", "prefix.package.some");
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withGradleIdeaExtPlugin()
        .withJavaPlugin()
        .addPostfix(
          "idea {",
          "  module {",
          "    settings {",
          "      packagePrefix['src/main/java'] = 'prefix.package.other'",
          "    }",
          "  }",
          "}")
        .generate());
    importingSettings.assertSourcePackagePrefix("project.main", "src/main/java", "prefix.package.other");
  }


  @Test
  public void testModuleTypesImport() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withGradleIdeaExtPluginIfCan()
        .withJavaPlugin()
        .addPostfix(
          "import org.jetbrains.gradle.ext.*",
          "idea.module.settings {",
          "    rootModuleType = 'EMPTY_MODULE'",
          "    moduleType[sourceSets.main] = 'WEB_MODULE'",
          "    }"
        ).generate());
    assertThat(importing.getModule("project").getModuleTypeName()).isEqualTo("EMPTY_MODULE");
    assertThat(importing.getModule("project.main").getModuleTypeName()).isEqualTo("WEB_MODULE");
    assertThat(importing.getModule("project.test").getModuleTypeName()).isEqualTo("JAVA_MODULE");
  }
}

class TestRunConfigurationImporter implements RunConfigurationImporter {

  private final String myTypeName;
  private final Map<String, Map<String, Object>> myConfigs = new HashMap<>();

  TestRunConfigurationImporter(@NotNull String typeName) {
    myTypeName = typeName;
  }

  @Override
  public void process(@NotNull Project project, @NotNull RunConfiguration runConfig, @NotNull Map<String, Object> cfg,
                      @NotNull IdeModifiableModelsProvider modelsProvider) {
    myConfigs.put(runConfig.getName(), cfg);
  }

  @Override
  public boolean canImport(@NotNull String typeName) {
    return myTypeName.equals(typeName);
  }

  @NotNull
  @Override
  public ConfigurationFactory getConfigurationFactory() {
    return UnknownConfigurationType.getInstance();
  }

  public Map<String, Map<String, Object>> getConfigs() {
    return myConfigs;
  }
}

class TestFacetConfigurationImporter implements FacetConfigurationImporter<Facet> {

  private final String myTypeName;

  private final Map<String, Map<String, Object>> myConfigs = new HashMap<>();

  TestFacetConfigurationImporter(@NotNull String typeName) {
    myTypeName = typeName;
  }

  @NotNull
  @Override
  public @Unmodifiable Collection<Facet> process(@NotNull Module module,
                                                 @NotNull String name,
                                                 @NotNull Map<String, Object> cfg,
                                                 @NotNull FacetManager facetManager) {
    myConfigs.put(name, cfg);
    return Collections.emptySet();
  }

  @Override
  public boolean canHandle(@NotNull String typeName) {
    return myTypeName.equals(typeName);
  }

  public Map<String, Map<String, Object>> getConfigs() {
    return myConfigs;
  }
}
