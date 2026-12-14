// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing;

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource;
import com.intellij.gradle.testFramework.annotations.TargetVersions;
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.externalSystem.autoimport.AutoImportProjectTrackerSettings;
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectTrackerSettings;
import com.intellij.openapi.externalSystem.model.DataNode;
import com.intellij.openapi.externalSystem.model.ProjectKeys;
import com.intellij.openapi.externalSystem.model.project.ModuleData;
import com.intellij.openapi.externalSystem.model.task.TaskData;
import com.intellij.openapi.externalSystem.service.project.IdeModifiableModelsProvider;
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager;
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil;
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil;
import com.intellij.openapi.module.JavaModuleType;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ArrayUtilRt;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.plugins.gradle.model.data.BuildParticipant;
import org.jetbrains.plugins.gradle.settings.CompositeDefinitionSource;
import org.jetbrains.plugins.gradle.settings.DistributionType;
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings;
import org.jetbrains.plugins.gradle.settings.GradleSettings;
import org.jetbrains.plugins.gradle.util.GradleModuleDataKt;
import org.jetbrains.plugins.gradle.util.GradleUtil;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;

import static com.intellij.gradle.testFramework.importing.GradleImportingFixtures.gradleImportingFixture;
import static com.intellij.openapi.roots.DependencyScope.COMPILE;
import static com.intellij.openapi.util.io.NioFiles.copyRecursively;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Vladislav.Soroka
 */
@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
public class GradleCompositeImportingTest {

  private final TestFixture<GradleImportingTestFixture> importingFixture;

  public GradleCompositeImportingTest(String gradleVersion) {
    importingFixture = gradleImportingFixture(gradleVersion);
  }

  @Test
  public void testBasicCompositeBuild() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    //enableGradleDebugWithSuspend();
    importing.createSettingsFile(importing.settingsScript(it -> it
      .setProjectName("adhoc")
      .includeBuild("../my-app")
      .includeBuild("../my-utils")
    ));

    importing.createProjectSubFile("../my-app/settings.gradle", importing.settingsScript(it -> it
      .setProjectName("my-app-name")
    ));
    importing.createProjectSubFile("../my-app/build.gradle", importing.script(it -> it
      .addGroup("org.sample")
      .addVersion("1.0")
      .withJavaPlugin()
      .addImplementationDependency("org.sample:number-utils:1.0")
      .addImplementationDependency("org.sample:string-utils:1.0")
    ));

    importing.createProjectSubFile("../my-utils/settings.gradle", importing.settingsScript(it -> it
      .setProjectName("my-utils")
      .include("number-utils", "string-utils")
    ));
    importing.createProjectSubFile("../my-utils/number-utils/build.gradle", importing.script(it -> it
      .addGroup("org.sample")
      .addVersion("1.0")
      .withJavaPlugin()
    ));
    importing.createProjectSubFile("../my-utils/string-utils/build.gradle", importing.script(it -> it
      .addGroup("org.sample")
      .addVersion("1.0")
      .withJavaPlugin()
      .withMavenCentral()
      .withJavaLibraryPlugin()
      .addApiDependency("org.apache.commons:commons-lang3:3.4")
    ));

    importing.importProject();

    importing.assertModules("adhoc",
                  "my-app", "my-app.main", "my-app.test",
                  "my-utils",
                  "my-utils.string-utils", "my-utils.string-utils.test", "my-utils.string-utils.main",
                  "my-utils.number-utils", "my-utils.number-utils.main", "my-utils.number-utils.test");

    String[] rootModules = new String[]{"adhoc", "my-app", "my-utils", "my-utils.string-utils", "my-utils.number-utils"};
    for (String rootModule : rootModules) {
      importing.assertModuleLibDeps(rootModule);
      importing.assertModuleModuleDeps(rootModule);
    }
    importing.assertModuleModuleDeps("my-app.main", "my-utils.number-utils.main", "my-utils.string-utils.main");
    importing.assertModuleModuleDepScope("my-app.main", "my-utils.number-utils.main", COMPILE);
    importing.assertModuleModuleDepScope("my-app.main", "my-utils.string-utils.main", COMPILE);
    importing.assertModuleLibDepScope("my-app.main", "Gradle: org.apache.commons:commons-lang3:3.4", COMPILE);

    assertTasksProjectPath("adhoc", importing.getProjectPath());
    if (importing.isGradleAtLeast("6.8")) {
      /* Has to be :my-app: as this is the name of the included build (rootProject.name) is not used for path construction */
      assertTasksProjectPath("my-app", importing.getProjectPath(), ":my-app:");
      assertTasksProjectPath("my-utils", importing.getProjectPath(), ":my-utils:");
    } else {
      assertTasksProjectPath("my-app", importing.path("../my-app"));
      assertTasksProjectPath("my-utils", importing.path("../my-utils"));
    }
  }

  @Test
  public void testIncludedBuildWithBuildSrc() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile("""
                         rootProject.name='adhoc'

                         includeBuild 'my-app'
                         """);

    importing.createProjectSubFile("my-app/settings.gradle", "rootProject.name = 'my-app'\n");
    importing.createProjectSubFile("my-app/build.gradle",
                         importing.createBuildScriptBuilder()
                           .generate());

    importing.createProjectSubFile("buildSrc/build.gradle",
                         importing.createBuildScriptBuilder()
                           .generate());

    importing.importProject();

    DataNode<ModuleData> myAppData = GradleUtil.findGradleModuleData(importing.getModule("my-app"));

    assertFalse(GradleModuleDataKt.isBuildSrcModule(myAppData.getData()));
    assertTrue(GradleModuleDataKt.isIncludedBuild(myAppData.getData()));

    DataNode<ModuleData> buildSrcData = GradleUtil.findGradleModuleData(importing.getModule("adhoc.buildSrc"));
    assertTrue(GradleModuleDataKt.isBuildSrcModule(buildSrcData.getData()));
  }

  @Test
  public void testCompositeBuildWithNestedModules() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile("rootProject.name = 'app'\n" +
                       "includeBuild 'lib'");

    importing.createProjectSubFile("lib/settings.gradle", """
      rootProject.name = 'lib'
      include 'runtime'
      include 'runtime:runtime-mod'""");
    importing.createProjectSubFile("lib/runtime/runtime-mod/build.gradle",
                         "apply plugin: 'java'\n" +
                         "group = 'my.group'");

    importing.importProject(importing.createBuildScriptBuilder()
                    .withJavaPlugin()
                    .addImplementationDependency("my.group:runtime-mod")
                    .generate());

    importing.assertModules("app", "app.main", "app.test",
                  "lib",
                  "lib.runtime",
                  "lib.runtime.runtime-mod", "lib.runtime.runtime-mod.main", "lib.runtime.runtime-mod.test");

    importing.assertModuleModuleDepScope("app.main", "lib.runtime.runtime-mod.main", COMPILE);

    assertTasksProjectPath("app", importing.getProjectPath());
    if (importing.isGradleAtLeast("6.8")) {
      assertTasksProjectPath("lib", importing.getProjectPath(), ":lib:");
    }
    else {
      assertTasksProjectPath("lib", importing.path("lib"));
    }
  }


  @Test
  public void testCompositeBuildWithNestedModulesSingleModulePerProject() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile("rootProject.name = 'app'\n" +
                       "includeBuild 'lib'");

    importing.createProjectSubFile("lib/settings.gradle", """
      rootProject.name = 'lib'
      include 'runtime'
      include 'runtime:runtime-mod'""");
    importing.createProjectSubFile("lib/runtime/runtime-mod/build.gradle",
                         "apply plugin: 'java'\n" +
                         "group = 'my.group'");

    importing.importProjectUsingSingeModulePerGradleProject(importing.createBuildScriptBuilder()
                                                    .withJavaPlugin()
                                                    .addImplementationDependency("my.group:runtime-mod")
                                                    .generate());

    importing.assertModules("app",
                  "lib",
                  "lib.runtime",
                  "lib.runtime.runtime-mod");

    importing.assertMergedModuleCompileModuleDepScope("app", "lib.runtime.runtime-mod");
  }


  @Test
  public void testCompositeBuildWithGradleProjectDuplicates() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile("""
                         rootProject.name = 'app'
                         include 'runtime'
                         includeBuild 'lib1'
                         includeBuild 'lib2'""");

    importing.createProjectSubFile("runtime/build.gradle",
                         "apply plugin: 'java'");


    importing.createProjectSubFile("lib1/settings.gradle", "rootProject.name = 'lib1'\n" +
                                                 "include 'runtime'");
    importing.createProjectSubFile("lib1/runtime/build.gradle",
                         "apply plugin: 'java'\n" +
                         "group = 'my.group.lib_1'");


    importing.createProjectSubFile("lib2/settings.gradle", "rootProject.name = 'lib2'\n" +
                                                 "include 'runtime'");
    importing.createProjectSubFile("lib2/runtime/build.gradle",
                         "apply plugin: 'java'\n" +
                         "group = 'my.group.lib_2'");

    importing.importProjectUsingSingeModulePerGradleProject(importing.script(it -> {
      it.withJavaPlugin()
        .addImplementationDependency(it.project(":runtime"))
        .addImplementationDependency("my.group.lib_1:runtime")
        .addImplementationDependency("my.group.lib_2:runtime");
    }));

    importing.assertModules("app", "app.runtime",
                  "lib1", "lib1.runtime",
                  "lib2", "lib2.runtime");

    importing.assertMergedModuleCompileModuleDepScope("app", "app.runtime");
    importing.assertMergedModuleCompileModuleDepScope("app", "lib1.runtime");
    importing.assertMergedModuleCompileModuleDepScope("app", "lib2.runtime");
  }


  @Test
  public void testCompositeBuildWithGradleProjectDuplicatesModulePerSourceSet() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile("""
                         rootProject.name = 'app'
                         include 'runtime'
                         includeBuild 'lib1'
                         includeBuild 'lib2'""");

    importing.createProjectSubFile("runtime/build.gradle",
                         "apply plugin: 'java'");


    importing.createProjectSubFile("lib1/settings.gradle", "rootProject.name = 'lib1'\n" +
                                                 "include 'runtime'");
    importing.createProjectSubFile("lib1/runtime/build.gradle",
                         "apply plugin: 'java'\n" +
                         "group = 'my.group.lib_1'");


    importing.createProjectSubFile("lib2/settings.gradle", "rootProject.name = 'lib2'\n" +
                                                 "include 'runtime'");
    importing.createProjectSubFile("lib2/runtime/build.gradle",
                         "apply plugin: 'java'\n" +
                         "group = 'my.group.lib_2'");

    // check for non-qualified module names
    importing.getCurrentExternalProjectSettings().setUseQualifiedModuleNames(false);
    importing.importProject(importing.script(it -> {
      it.withJavaPlugin()
        .addImplementationDependency(it.project(":runtime"))
        .addImplementationDependency("my.group.lib_1:runtime")
        .addImplementationDependency("my.group.lib_2:runtime");
    }));

    importing.assertModules("app", "app_main", "app_test",
                  "app-runtime", "app-runtime_main", "app-runtime_test",
                  "lib1", "lib1-runtime", "lib1-runtime_main", "lib1-runtime_test",
                  "lib2", "lib2-runtime", "lib2-runtime_main", "lib2-runtime_test");

    importing.assertModuleModuleDepScope("app_main", "app-runtime_main", COMPILE);
    importing.assertModuleModuleDepScope("app_main", "lib1-runtime_main", COMPILE);
    importing.assertModuleModuleDepScope("app_main", "lib2-runtime_main", COMPILE);
  }


  @Test
  public void testCompositeBuildWithProjectNameDuplicates() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    IdeModifiableModelsProvider modelsProvider = ProjectDataManager.getInstance().createModifiableModelsProvider(importing.getProject());
    modelsProvider.newModule(importing.getProjectPath() + "/api.iml", JavaModuleType.getModuleType().getId());
    modelsProvider.newModule(importing.getProjectPath() + "/api_main.iml", JavaModuleType.getModuleType().getId());
    modelsProvider.newModule(importing.getProjectPath() + "/my-app-api.iml", JavaModuleType.getModuleType().getId());
    modelsProvider.newModule(importing.getProjectPath() + "/my-app-api_main.iml", JavaModuleType.getModuleType().getId());
    modelsProvider.newModule(importing.getProjectPath() + "/my-utils-api.iml", JavaModuleType.getModuleType().getId());
    modelsProvider.newModule(importing.getProjectPath() + "/my-utils-api_main.iml", JavaModuleType.getModuleType().getId());
    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(modelsProvider::commit));

    importing.createSettingsFile("""
                         rootProject.name='adhoc'

                         includeBuild '../my-app'
                         includeBuild '../my-utils'""");

    // Project configuration without an existing directory is not allowed
    importing.createProjectSubDir("../my-app/api");
    importing.createProjectSubDir("../my-utils/string-utils");
    importing.createProjectSubDir("../my-utils/number-utils");
    importing.createProjectSubDir("../my-utils/api");

    importing.createProjectSubFile("../my-app/settings.gradle", """
      rootProject.name = 'my-app'
      include 'api'
      """);
    importing.createProjectSubFile("../my-app/build.gradle",
                         importing.createBuildScriptBuilder()
                           .withJavaPlugin()
                           .addGroup("org.sample")
                           .addVersion("1.0")
                           .addImplementationDependency("org.sample:number-utils:1.0")
                           .addImplementationDependency("org.sample:string-utils:1.0")
                           .project(":api", it -> {
                             it
                               .withJavaPlugin()
                               .addImplementationDependency("commons-lang:commons-lang:2.6");
                           })
                           .generate());

    importing.createProjectSubFile("../my-utils/settings.gradle",
                         "rootProject.name = 'my-utils'\n" +
                         "include 'number-utils', 'string-utils', 'api'");
    importing.createProjectSubFile("../my-utils/build.gradle",
                         importing.createBuildScriptBuilder()
                           .subprojects(it -> {
                             it.addGroup("org.sample")
                               .addVersion("1.0")
                               .withJavaLibraryPlugin();
                           })
                           .project(":string-utils", it -> {
                             it.withMavenCentral();
                             it.addApiDependency("org.apache.commons:commons-lang3:3.4");
                           })
                           .project(":api", it -> { it.addApiDependency("junit:junit:4.11"); })
                           .generate());

    // check for non-qualified module names
    importing.getCurrentExternalProjectSettings().setUseQualifiedModuleNames(false);
    importing.importProject();

    String myAppApiModuleName = importing.getTestDir().getFileName() + "-my-app-api";
    String myAppApiMainModuleName = importing.getTestDir().getFileName() + "-my-app-api_main";
    String myUtilsApiMainModuleName = "org.sample-my-utils-api_main";
    importing.assertModules(
      // non-gradle modules
      "api", "api_main", "my-app-api", "my-app-api_main", "my-utils-api", "my-utils-api_main",
      // generated modules by gradle import
      "adhoc",
      "my-app", "my-app_main", "my-app_test",
      myAppApiModuleName, myAppApiMainModuleName, "my-app-api_test",
      "my-utils",
      "org.sample-my-utils-api", myUtilsApiMainModuleName, "my-utils-api_test",
      "string-utils", "string-utils_main", "string-utils_test",
      "number-utils", "number-utils_main", "number-utils_test"
    );

    String[] emptyModules =
      new String[]{
        // non-gradle modules
        "api", "api_main", "my-app-api", "my-app-api_main", "my-utils-api", "my-utils-api_main",
        // generated modules by gradle import
        "adhoc", "my-app", myAppApiModuleName, "my-utils", "string-utils", "number-utils"};
    for (String rootModule : emptyModules) {
      importing.assertModuleLibDeps(rootModule);
      importing.assertModuleModuleDeps(rootModule);
    }
    importing.assertModuleModuleDeps("my-app_main", "number-utils_main", "string-utils_main");
    importing.assertModuleModuleDepScope("my-app_main", "number-utils_main", COMPILE);
    importing.assertModuleModuleDepScope("my-app_main", "string-utils_main", COMPILE);
    importing.assertModuleLibDepScope("my-app_main", "Gradle: org.apache.commons:commons-lang3:3.4", COMPILE);

    // my-app api project
    importing.assertModuleModuleDeps(myAppApiMainModuleName);
    importing.assertModuleLibDeps(myAppApiMainModuleName, "Gradle: commons-lang:commons-lang:2.6");
    importing.assertModuleLibDepScope(myAppApiMainModuleName, "Gradle: commons-lang:commons-lang:2.6", COMPILE);

    importing.assertModuleModuleDeps(myUtilsApiMainModuleName);
    //assertModuleLibDeps("my-utils-api_main", "Gradle: junit:junit:4.11");
    importing.assertModuleLibDepScope(myUtilsApiMainModuleName, "Gradle: junit:junit:4.11", COMPILE);
    //assertModuleLibDepScope("my-utils-api_main", "Gradle: org.hamcrest:hamcrest-core:1.3", COMPILE);
  }

  @Test
  public void testApiDependenciesAreImported() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile("rootProject.name = \"project-b\"\n" +
                       "includeBuild 'project-a'");

    importing.createProjectSubFile("project-a/settings.gradle",
                                                      "rootProject.name = \"project-a\"\n" +
                                                      "include 'core', 'ext'");

    importing.createProjectSubFile("project-a/core/build.gradle",
                         importing.createBuildScriptBuilder()
                           .withMavenCentral()
                           .withKotlinJvmPlugin()
                           .withJavaLibraryPlugin()
                           .generate());

    importing.createProjectSubFile("project-a/ext/build.gradle",
                         importing.createBuildScriptBuilder()
                           .withMavenCentral()
                           .withKotlinJvmPlugin()
                           .withJavaLibraryPlugin()
                           .addGroup("myGroup.projectA")
                           .addVersion("1.0-SNAPSHOT")
                           .addDependency("api project(':core')")
                           .generate());

    importing.createProjectSubFile("project-a/build.gradle", "");

    importing.importProject(importing.createBuildScriptBuilder()
                    .addPostfix("apply plugin: 'java-library'",
                                "group = 'myGroup'",
                                "version = '1.0-SNAPSHOT'",
                                "dependencies {",
                                "    api 'myGroup.projectA:ext:1.0-SNAPSHOT'",
                                "}"
                    )
                    .generate());

    importing.assertModules("project-a",
                  "project-a.core", "project-a.core.main", "project-a.core.test",
                  "project-a.ext", "project-a.ext.main", "project-a.ext.test",
                  "project-b", "project-b.main", "project-b.test");

    importing.assertModuleModuleDeps("project-b.main", "project-a.ext.main", "project-a.core.main");
  }


  @Test
  public void testTransitiveSourceSetDependenciesAreImported() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile("rootProject.name = \"project-b\"\n" +
                       "includeBuild 'project-a'");

    importing.createProjectSubFile("project-a/settings.gradle", "rootProject.name = \"project-a\"");

    importing.createProjectSubFile("project-a/build.gradle", importing.script(it -> {
      it.withIdeaPlugin()
        .withJavaPlugin()
        .addGroup("myGroup")
        .addVersion("1.0-SNAPSHOT")
        .addPrefix(
          "sourceSets {",
          "    util {",
          "        java.srcDir 'src/util/java'",
          "        resources.srcDir 'src/util/resources'",
          "    }",
          "}",
          "configurations {",
          "  implementation {",
          "    extendsFrom utilImplementation",
          "  }",
          "}",
          "jar {",
          "  from sourceSets.util.output",
          "}",
          "compileJava {",
          "    dependsOn(compileUtilJava)",
          "}")
        .addImplementationDependency(it.code("sourceSets.util.output"));
    }));
    importing.createProjectSubFile("project-a/src/main/java/my/pack/Clazz.java", "package my.pack; public class Clazz{};");
    importing.createProjectSubFile("project-a/src/main/util/my/pack/Util.java", "package my.pack; public class Util{};");

    importing.createProjectSubFile("src/main/java/my/pack/ClazzB.java", "package my.pack; public class CLazzB{};");
    importing.importProject(importing.script(it -> {
      it.withIdeaPlugin()
        .withJavaPlugin()
        .addGroup("myGroup")
        .addVersion("1.0-SNAPSHOT")
        .addImplementationDependency("myGroup:project-a:1.0-SNAPSHOT");
    }));

    importing.assertModules("project-a",
                  "project-a.main", "project-a.test", "project-a.util",
                  "project-b", "project-b.main", "project-b.test");

    importing.assertModuleModuleDeps("project-b.main",  "project-a.main", "project-a.util");
  }

  @Test
  public void testProjectWithCompositePluginDependencyImported() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile("includeBuild('plugin'); includeBuild('consumer')");
    importing.createProjectSubFile("plugin/settings.gradle", "rootProject.name = 'test-plugin'");
    importing.createProjectSubFile("plugin/build.gradle", importing.script(it -> {
      it.withJavaPlugin()
        .addGroup("myGroup")
        .addVersion("1.0");
    }));

    // consumer need to be complicated to display the issue
    importing.createProjectSubFile("consumer/settings.gradle",
                         """
                           pluginManagement {
                             resolutionStrategy {
                               eachPlugin {
                                 println "resolving ${requested.id.id} dependency"
                                 if(requested.id.id == "test-plugin") {
                                   useModule("myGroup:test-plugin:1.0")
                                 }
                               }
                             }
                           }
                           include 'library'""");
    importing.createProjectSubFile("consumer/build.gradle", importing.createBuildScriptBuilder()
      .addPostfix(
        "plugins {",
        " id 'test-plugin' apply false",
        "}",
        "subprojects {",
        "  apply plugin: 'java'",
        "}"
      )
      .generate());
    // sourceSets here will fail to evaluate if parent project was not evaluated successfully
    // because of missing test-plugin, caused by bad included build evaluation order.
    importing.createProjectSubFile("consumer/library/build.gradle", importing.createBuildScriptBuilder()
      .addPostfix(
        "sourceSets {",
        "  integrationTest ",
        "}"
      )
      .generate());

    importing.importProject("");

    importing.assertModules("project",
                  "plugin", "plugin.main", "plugin.test",
                  "consumer", "consumer.library", "consumer.library.main", "consumer.library.test", "consumer.library.integrationTest");
  }



  @Test
  public void testSubstituteDependencyWithRootProject() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    if (importing.isGradleAtLeast("6.6")) {
      importing.createSettingsFile("""
                         rootProject.name = "root-project"
                         include 'sub-project'
                         includeBuild('included-project') { dependencySubstitution { substitute module('my.grp:myId') using project(':') } }""");
    } else {
      importing.createSettingsFile("""
                         rootProject.name = "root-project"
                         include 'sub-project'
                         includeBuild('included-project') { dependencySubstitution { substitute module('my.grp:myId') with project(':') } }""");
    }


    importing.createProjectSubFile("sub-project/build.gradle",
                         importing.createBuildScriptBuilder()
                           .withJavaPlugin()
                           .addDependency("implementation 'my.grp:myId:1.0'")
                           .generate());

    importing.createProjectSubFile("included-project/settings.gradle", "rootProject.name = 'myId'");
    importing.createProjectSubFile("included-project/build.gradle",
                         importing.createBuildScriptBuilder()
                           .withJavaPlugin()
                           .addGroup("my.grp")
                           .addVersion("1.0")
                           .generate());

    importing.importProject("");

    importing.assertModules("root-project",
                  "root-project.sub-project", "root-project.sub-project.main", "root-project.sub-project.test",
                  "included-project", "included-project.main", "included-project.test");

    importing.assertModuleModuleDeps("root-project.sub-project.main", "included-project.main");
  }

  @Test
  public void testScopeUpdateForSubstituteDependency() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile("""
                         rootProject.name = 'pA'
                         include 'pA-1', 'pA-2'
                         includeBuild('pB')
                         includeBuild('pC')""");

    importing.createProjectSubFile("pB/settings.gradle");
    importing.createProjectSubFile("pC/settings.gradle");

    importing.createProjectSubFile("pA-1/build.gradle",
                         importing.createBuildScriptBuilder()
                           .applyPlugin("java-library")
                           .addDependency("implementation 'group:pC'")
                           .generate());

    importing.createProjectSubFile("pA-2/build.gradle",
                         importing.createBuildScriptBuilder()
                           .applyPlugin("java-library")
                           .addDependency("implementation project(':pA-1')")
                           .addDependency("implementation 'group:pB'")
                           .generate());

    importing.createProjectSubFile("pB/build.gradle",
                         importing.createBuildScriptBuilder()
                           .addPostfix("group = 'group'")
                           .applyPlugin("java-library")
                           .addDependency("api 'group:pC'")
                           .generate());

    importing.createProjectSubFile("pC/build.gradle",
                         importing.createBuildScriptBuilder()
                           .addPostfix("group = 'group'")
                           .applyPlugin("java-library")
                           .generate());

    //enableGradleDebugWithSuspend();
    importing.importProject("");

    importing.assertModules("pA",
                  "pA.pA-1", "pA.pA-1.main", "pA.pA-1.test",
                  "pA.pA-2", "pA.pA-2.main", "pA.pA-2.test",
                  "pB", "pB.main", "pB.test",
                  "pC", "pC.main", "pC.test");

    importing.assertModuleModuleDepScope("pA.pA-2.main", "pC.main", COMPILE);
  }

  @Test
  @Disabled
  public void testIdeCompositeBuild() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile("rootProject.name='rootProject'\n");
    // generate Gradle wrapper files for the test
    importing.importProject();

    // create files for the first "included" build1
    importing.createProjectSubFile("build1/settings.gradle", """
      rootProject.name = 'project1'
      include 'utils'
      """);
    importing.createProjectSubFile("build1/build.gradle",
                         importing.createBuildScriptBuilder()
                           .addGroup("org.build1")
                           .addVersion("1.0")
                           .withJavaPlugin()
                           .addImplementationDependency("org.build2:project2:1.0")
                           .addImplementationDependency("org.build2:utils:1.0")
                           .generate());
    importing.createProjectSubFile("build1/utils/build.gradle",
                         """
                           apply plugin: 'java'
                           group 'org.build1'
                           version '1.0'
                           """);
    // use Gradle wrapper of the test root project
    copyRecursively(importing.getProjectPath("gradle"), importing.getProjectPath("build1"));

    // create files for the second "included" build2
    importing.createProjectSubFile("build2/settings.gradle", """
      rootProject.name = 'project2'
      include 'utils'
      """);
    importing.createProjectSubFile("build2/build.gradle",
                         """
                           apply plugin: 'java'
                           group 'org.build2'
                           version '1.0'
                           """);
    importing.createProjectSubFile("build2/utils/build.gradle",
                         """
                           apply plugin: 'java'
                           group 'org.build2'
                           version '1.0'
                           """);
    // use Gradle wrapper of the test root project
    copyRecursively(importing.getProjectPath("gradle"), importing.getProjectPath("build2"));

    AutoImportProjectTrackerSettings importProjectTrackerSettings = AutoImportProjectTrackerSettings.getInstance(importing.getProject());
    ExternalSystemProjectTrackerSettings.AutoReloadType autoReloadType = importProjectTrackerSettings.getAutoReloadType();
    try {
      importProjectTrackerSettings.setAutoReloadType(ExternalSystemProjectTrackerSettings.AutoReloadType.NONE);

      GradleProjectSettings build1Settings = linkProject(importing.path("build1"));
      linkProject(importing.path("build2"));

      addToComposite(importing.getCurrentExternalProjectSettings(), "project1", importing.path("build1"));
      addToComposite(importing.getCurrentExternalProjectSettings(), "project2", importing.path("build2"));
      addToComposite(build1Settings, "project2", importing.path("build2"));

      ExternalSystemUtil.refreshProject(importing.path("build2"), importing.createImportSpec());
      ExternalSystemUtil.refreshProject(importing.path("build1"), importing.createImportSpec());

      importing.importProject(importing.createBuildScriptBuilder()
                      .withJavaPlugin()
                      .addImplementationDependency("org.build1:project1:1.0")
                      .addImplementationDependency("org.build1:utils:1.0")
                      .addImplementationDependency("org.build2:utils:1.0")
                      .generate());

      importing.assertModules(
        "rootProject", "rootProject.main", "rootProject.test",
        "project1", "project1.main", "project1.test",
        "project1.utils", "project1.utils.main", "project1.utils.test",
        "project2", "project2.main", "project2.test",
        "project2.utils", "project2.utils.main", "project2.utils.test"
      );

      importing.assertModuleLibDeps("rootProject.main", ArrayUtilRt.EMPTY_STRING_ARRAY);
      importing.assertModuleModuleDeps("rootProject.main", "project1.main", "project1.utils.main", "project2.utils.main", "project2.main");
    }
    finally {
      importProjectTrackerSettings.setAutoReloadType(autoReloadType);
    }
  }

  @Test
  public void testNestedCompositeBuilds() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile("rootProject.name = 'root'\n" +
                       "includeBuild('A')");
    importing.createProjectSubFile("A/settings.gradle", "includeBuild('AA')");
    importing.createProjectSubFile("A/AA/settings.gradle", "includeBuild('AAA')");
    importing.createProjectSubFile("A/AA/AAA/settings.gradle");

    importing.importProject("");

    // Gradle 8 changes the IdentityPath return value
    if (importing.isGradleAtLeast("8.0")) {
      importing.assertModules("root", "A", "A.AA", "A.AA.AAA");
    } else {
      importing.assertModules("root", "A", "AA", "AAA");
    }
  }

  @Test
  @TargetVersions("8.0+")
  public void testNestedCompositeBuildsWithDuplicateNames() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile("""
     rootProject.name = 'root'
     includeBuild('doppelganger')
     includeBuild('nested')
    """);
    importing.createProjectSubFile("nested/settings.gradle", """
      includeBuild('doppelganger')
    """);
    importing.createProjectSubFile("doppelganger/settings.gradle", "include('module')");
    importing.createProjectSubFile("doppelganger/module/build.gradle", "//empty");
    importing.createProjectSubFile("nested/doppelganger/settings.gradle", "include('module')");
    importing.createProjectSubFile("nested/doppelganger/module/build.gradle", "//empty");

    importing.importProject("");

    importing.assertModules("root", "nested", "doppelganger", "nested.doppelganger", "doppelganger.module", "nested.doppelganger.module");
  }

  @Test
  @TargetVersions("6.8+") // https://docs.gradle.org/6.8-rc-1/release-notes.html#desired-cycles-between-builds-are-now-fully-supported
  public void testNestedCyclicCompositeBuilds() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile("""
                         rootProject.name = 'root'
                         includeBuild('A')
                         includeBuild('B')
                         includeBuild('C')
                         includeBuild('.')""");
    importing.createProjectSubFile("A/settings.gradle", "includeBuild('AA')");
    importing.createProjectSubFile("A/AA/settings.gradle", "includeBuild('AAA')");
    importing.createProjectSubFile("A/AA/AAA/settings.gradle");

    importing.createProjectSubFile("B/settings.gradle", "includeBuild('../C')\n" +
                                              "includeBuild('../D')");

    importing.createProjectSubFile("C/settings.gradle", "includeBuild('..')\n" +
                                              "includeBuild('../D')");

    importing.createProjectSubFile("D/settings.gradle", "includeBuild('../A')\n" +
                                              "includeBuild('../C')");

    importing.importProject("");

    // Gradle 8 changes the IdentityPath return value
    if (importing.isGradleAtLeast("8.0")) {
      importing.assertModules("root",
                    "A", "A.AA", "A.AA.AAA",
                    "B",
                    "C",
                    "D");
    } else {
      importing.assertModules("root",
                    "A", "AA", "AAA",
                    "B",
                    "C",
                    "D");
    }
  }

  private static void addToComposite(GradleProjectSettings settings, String buildRootProjectName, String buildPath) {
    GradleProjectSettings.CompositeBuild compositeBuild = settings.getCompositeBuild();
    if (compositeBuild == null) {
      compositeBuild = new GradleProjectSettings.CompositeBuild();
      compositeBuild.setCompositeDefinitionSource(CompositeDefinitionSource.IDE);
      settings.setCompositeBuild(compositeBuild);
    }
    assert compositeBuild.getCompositeDefinitionSource() == CompositeDefinitionSource.IDE;

    compositeBuild.setCompositeDefinitionSource(CompositeDefinitionSource.IDE);
    BuildParticipant buildParticipant = new BuildParticipant();
    buildParticipant.setRootProjectName(buildRootProjectName);
    buildParticipant.setRootPath(buildPath);
    compositeBuild.getCompositeParticipants().add(buildParticipant);
  }

  private GradleProjectSettings linkProject(String path) {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleProjectSettings projectSettings = new GradleProjectSettings();
    projectSettings.setExternalProjectPath(path);
    projectSettings.setDistributionType(DistributionType.DEFAULT_WRAPPED);
    GradleSettings.getInstance(importing.getProject()).linkProject(projectSettings);
    return projectSettings;
  }

  private void assertTasksProjectPath(@NotNull String moduleName, @NotNull String expectedTaskProjectPath) {
    assertTasksProjectPath(moduleName, expectedTaskProjectPath, "");
  }

  private void assertTasksProjectPath(@NotNull String moduleName,
                                      @NotNull String expectedTaskProjectPath,
                                      @NotNull String expectedTaskPrefix) {
    GradleImportingTestFixture importing = importingFixture.get();
    for (DataNode<TaskData> node : ExternalSystemApiUtil
      .findAll(GradleUtil.findGradleModuleData(importing.getModule(moduleName)), ProjectKeys.TASK)) {
      TaskData taskData = node.getData();
      String actualTaskProjectPath = taskData.getLinkedExternalProjectPath();
      expectedTaskProjectPath = FileUtil.toCanonicalPath(expectedTaskProjectPath);
      actualTaskProjectPath = FileUtil.toCanonicalPath(actualTaskProjectPath);
      assertEquals(expectedTaskProjectPath, actualTaskProjectPath);
      assertThat(taskData.getName()).startsWith(expectedTaskPrefix);
    }
  }
}
