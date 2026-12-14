// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing;

import com.intellij.gradle.testFramework.GradleTestVersions;
import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource;
import com.intellij.gradle.testFramework.annotations.TargetVersions;
import com.intellij.gradle.testFramework.importing.GradleImportingFixtureOptions;
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture;
import com.intellij.ide.highlighter.ModuleFileType;
import com.intellij.java.workspace.entities.JavaModuleSettingsKt;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.externalSystem.model.DataNode;
import com.intellij.openapi.externalSystem.model.ExternalProjectInfo;
import com.intellij.openapi.externalSystem.model.ProjectKeys;
import com.intellij.openapi.externalSystem.model.project.ModuleData;
import com.intellij.openapi.externalSystem.model.task.TaskData;
import com.intellij.openapi.externalSystem.service.project.IdeModifiableModelsProvider;
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager;
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil;
import com.intellij.openapi.module.JavaModuleType;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.projectRoots.ProjectJdkTable;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.roots.ModifiableRootModel;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.TestModuleProperties;
import com.intellij.platform.backend.workspace.WorkspaceModel;
import com.intellij.platform.workspace.jps.entities.ModuleId;
import com.intellij.pom.java.AcceptedLanguageLevelsSettings;
import com.intellij.pom.java.JavaRelease;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.PsiJavaModule;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ArrayUtilRt;
import com.intellij.util.SystemProperties;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.plugins.gradle.model.ExternalProject;
import org.jetbrains.plugins.gradle.service.project.GradleProjectResolverUtil;
import org.jetbrains.plugins.gradle.service.project.data.ExternalProjectDataCache;
import org.jetbrains.plugins.gradle.util.GradleConstants;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;

import static com.intellij.gradle.testFramework.importing.GradleImportingFixtures.gradleImportingFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.jetbrains.plugins.gradle.importing.GradleJavaImportingFixtures.gradleJavaImportingFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Vladislav.Soroka
 */
@SuppressWarnings("GrUnresolvedAccess") // ignore unresolved code for injected Groovy Gradle DSL
@TestApplication
@ParameterizedClass(name = "with Gradle-{0}", quoteTextArguments = false)
// It's sufficient to run the test against one gradle version
@GradleImportingVersionsSource(GradleTestVersions.BASE_GRADLE_VERSION)
public class GradleMiscImportingTest {

  private final TestFixture<GradleImportingTestFixture> importingFixture;
  private final TestFixture<GradleJavaImportingTestFixture> javaFixture;

  public GradleMiscImportingTest(String gradleVersion) {
    importingFixture = gradleImportingFixture(gradleVersion, options -> options.setAssumeGradleVersion(GradleImportingFixtureOptions.NO_VERSION_CHECK));
    javaFixture = gradleJavaImportingFixture(importingFixture);
  }

  @BeforeEach
  public void setUp() {
    AcceptedLanguageLevelsSettings.allowLevel(
      importingFixture.get().getTestRootDisposable(),
      LanguageLevel.getEntries().get(LanguageLevel.HIGHEST.ordinal() + 1)
    );
  }

  @Test
  public void testTestModuleProperties() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.importProject(
      "apply plugin: 'java'"
    );

    importing.assertModules("project", "project.main", "project.test");

    final Module testModule = importing.getModule("project.test");
    TestModuleProperties testModuleProperties = TestModuleProperties.getInstance(testModule);
    assertEquals("project.main", testModuleProperties.getProductionModuleName());

    final Module productionModule = importing.getModule("project.main");
    assertSame(productionModule, testModuleProperties.getProductionModule());
  }

  @Test
  public void testTestModulePropertiesForModuleWithHyphenInName() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile("rootProject.name='my-project'");
    importing.importProject(
      "apply plugin: 'java'"
    );

    importing.assertModules("my-project", "my-project.main", "my-project.test");

    final Module testModule = importing.getModule("my-project.test");
    TestModuleProperties testModuleProperties = TestModuleProperties.getInstance(testModule);
    assertEquals("my-project.main", testModuleProperties.getProductionModuleName());
  }

  @Test
  public void testInheritProjectJdkForModules() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.importProject(
      "apply plugin: 'java'"
    );

    importing.assertModules("project", "project.main", "project.test");
    assertTrue(ModuleRootManager.getInstance(importing.getModule("project")).isSdkInherited());
    assertTrue(ModuleRootManager.getInstance(importing.getModule("project.main")).isSdkInherited());
    assertTrue(ModuleRootManager.getInstance(importing.getModule("project.test")).isSdkInherited());
  }

  @Test
  public void testLanguageLevel() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleJavaImportingTestFixture javaImporting = javaFixture.get();
    importing.importProject(
      """
        apply plugin: 'java'
        java.sourceCompatibility = 1.5
        compileTestJava {
          sourceCompatibility = 1.8
        }
        """
    );

    importing.assertModules("project", "project.main", "project.test");
    assertEquals(LanguageLevel.JDK_1_5, javaImporting.getLanguageLevelForModule("project"));
    assertEquals(LanguageLevel.JDK_1_5, javaImporting.getLanguageLevelForModule("project.main"));
    assertEquals(LanguageLevel.JDK_1_8, javaImporting.getLanguageLevelForModule("project.test"));
  }

  @Test
  public void testPreviewLanguageLevel() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleJavaImportingTestFixture javaImporting = javaFixture.get();
    LanguageLevel highest = JavaRelease.getHighest();
    LanguageLevel highestPreview = highest.getPreviewLevel();
    importing.importProject(
      "apply plugin: 'java'\n" +
      "java.sourceCompatibility = " + highest.feature() + "\n" +
      "compileTestJava {\n" +
      "  sourceCompatibility = " + highest.feature() + "\n" +
      "  options.compilerArgs << '--enable-preview'" +
      "}\n"
    );

    importing.assertModules("project", "project.main", "project.test");
    assertEquals(highest, javaImporting.getLanguageLevelForModule("project"));
    assertEquals(highest, javaImporting.getLanguageLevelForModule("project.main"));
    assertEquals(highestPreview, javaImporting.getLanguageLevelForModule("project.test"));
  }

  @Test
  public void testTargetLevel() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleJavaImportingTestFixture javaImporting = javaFixture.get();
    importing.importProject(
      """
        apply plugin: 'java'
        java.targetCompatibility = 1.8
        compileJava {
          targetCompatibility = 1.5
        }
        """
    );

    importing.assertModules("project", "project.main", "project.test");
    assertEquals("1.5", javaImporting.getBytecodeTargetLevelForModule("project.main"));
    assertEquals("1.8", javaImporting.getBytecodeTargetLevelForModule("project.test"));

  }

  @Test
  public void testCompilerArguments() {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleJavaImportingTestFixture javaImporting = javaFixture.get();
    importing.createProjectConfig(importing.script(it -> it
      .withJavaPlugin()
      .compileTestJava(task -> {
        task.code("options.compilerArgs << '-param1' << '-param2'");
      })
    ));
    importing.importProject();
    importing.assertModules("project", "project.main", "project.test");
    javaImporting.assertProjectCompilerArgumentsVersion();
    javaImporting.assertModuleCompilerArgumentsVersion("project");
    javaImporting.assertModuleCompilerArgumentsVersion("project.main");
    javaImporting.assertModuleCompilerArgumentsVersion("project.test", "-param1", "-param2");

    importing.createProjectConfig(importing.script(it -> it
      .withJavaPlugin()
      .compileJava(task -> {
        task.code("options.compilerArgs << '-param'");
      })
      .compileTestJava(task -> {
        task.code("options.compilerArgs << '-param'");
      })
    ));
    importing.importProject();
    importing.assertModules("project", "project.main", "project.test");
    javaImporting.assertProjectCompilerArgumentsVersion("-param");
    javaImporting.assertModuleCompilerArgumentsVersion("project", "-param");
    javaImporting.assertModuleCompilerArgumentsVersion("project.main", "-param");
    javaImporting.assertModuleCompilerArgumentsVersion("project.test", "-param");
  }

  @Test
  public void testCompilerArgumentsProvider() {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleJavaImportingTestFixture javaImporting = javaFixture.get();
    importing.createProjectConfig(importing.script(it -> it
      .withJavaPlugin()
      .addPrefix("""
                   class GStringArgumentProvider implements CommandLineArgumentProvider {
                       @Input
                       String value
                   
                       @Override
                       Iterable<String> asArguments() {
                           { return ["-DgString=${value}"] }
                       }
                   }
                   
                   class JavaStringArgumentProvider implements CommandLineArgumentProvider {
                       @Input
                       String value
                   
                       @Override
                       Iterable<String> asArguments() {
                           { return ["-Dstring=" + value] }
                       }
                   }
                   """)
      .compileJava(task -> {
        task.code("options.compilerArgumentProviders.add(new GStringArgumentProvider(value: \"Str1\"))");
        task.code("options.compilerArgumentProviders.add(new JavaStringArgumentProvider(value: \"Str2\"))");
      })
    ));
    importing.importProject();

    javaImporting.assertModuleCompilerArgumentsVersion("project.main", "-DgString=Str1", "-Dstring=Str2");
  }

  @Test
  public void testJdkName() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleJavaImportingTestFixture javaImporting = javaFixture.get();
    importing.assumeOnLocalEnvironmentOnly("JDK should be explicitly defined by the test environment");
    Sdk myJdk = IdeaTestUtil.getMockJdk17("MyJDK");
    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> ProjectJdkTable.getInstance().addJdk(myJdk, importing.getProject())));
    importing.importProject(
      """
        apply plugin: 'java'
        apply plugin: 'idea'
        idea {
          module {
            jdkName = 'MyJDK'
          }
        }
        """
    );

    importing.assertModules("project", "project.main", "project.test");
    assertSame(javaImporting.getSdkForModule("project.main"), myJdk);
    assertSame(javaImporting.getSdkForModule("project.test"), myJdk);
  }

  @Test
  public void testUnloadedModuleImport() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.importProject(
      "apply plugin: 'java'"
    );
    importing.assertModules("project", "project.main", "project.test");

    EdtTestUtil.runInEdtAndWait(() -> ModuleManager.getInstance(importing.getProject()).setUnloadedModulesSync(List.of("project", "project.main")));
    importing.assertModules("project.test");

    importing.importProject();
    importing.assertModules("project.test");
  }

  @Test
  public void testESLinkedProjectIds() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    // Project configuration without an existing directory is not allowed
    importing.createProjectSubDir("app");
    importing.createProjectSubDir("util");

    importing.createProjectSubDir("included-build/util");
    importing.createProjectSubDir("included-build/buildSrc/util");

    importing.createProjectSubDir("buildSrc/buildSrcSubProject");
    importing.createProjectSubDir("buildSrc/util");

    // main build
    importing.createSettingsFile("""
                         rootProject.name = 'multiproject'
                         include ':app'
                         include ':util'
                         includeBuild 'included-build'""");
    importing.createProjectSubFile("build.gradle", "allprojects { apply plugin: 'java' }");

    // main buildSrc
    importing.createProjectSubFile("buildSrc/settings.gradle", "include ':buildSrcSubProject'\n" +
                                                     "include ':util'");
    importing.createProjectSubFile("buildSrc/build.gradle", "allprojects { apply plugin: 'java' }");

    // included build with buildSrc
    importing.createProjectSubFile("included-build/settings.gradle", "rootProject.name = 'inc-build'\n" +
                                                           "include ':util'");
    importing.createProjectSubFile("included-build/buildSrc/settings.gradle", "include ':util'");

    importing.importProject();
    importing.assertModules(
      "multiproject",
      "multiproject.main",
      "multiproject.test",

      "multiproject.buildSrc",
      "multiproject.buildSrc.main",
      "multiproject.buildSrc.test",

      "multiproject.buildSrc.buildSrcSubProject",
      "multiproject.buildSrc.buildSrcSubProject.main",
      "multiproject.buildSrc.buildSrcSubProject.test",

      "multiproject.buildSrc.util",
      "multiproject.buildSrc.util.main",
      "multiproject.buildSrc.util.test",

      "multiproject.app",
      "multiproject.app.main",
      "multiproject.app.test",

      "multiproject.util",
      "multiproject.util.main",
      "multiproject.util.test",

      "included-build",
      "included-build.util",

      "included-build.buildSrc",
      "included-build.buildSrc.util",
      "included-build.buildSrc.main",
      "included-build.buildSrc.test"
    );

    assertExternalProjectId("multiproject", "multiproject");
    assertExternalProjectId("multiproject.main", "multiproject:main");
    assertExternalProjectId("multiproject.test", "multiproject:test");

    assertExternalProjectId("multiproject.buildSrc", ":buildSrc");
    assertExternalProjectId("multiproject.buildSrc.main", ":buildSrc:main");
    assertExternalProjectId("multiproject.buildSrc.test", ":buildSrc:test");

    assertExternalProjectId("multiproject.buildSrc.buildSrcSubProject", ":buildSrc:buildSrcSubProject");
    assertExternalProjectId("multiproject.buildSrc.buildSrcSubProject.main", ":buildSrc:buildSrcSubProject:main");
    assertExternalProjectId("multiproject.buildSrc.buildSrcSubProject.test", ":buildSrc:buildSrcSubProject:test");

    assertExternalProjectId("multiproject.buildSrc.util", ":buildSrc:util");
    assertExternalProjectId("multiproject.buildSrc.util.main", ":buildSrc:util:main");
    assertExternalProjectId("multiproject.buildSrc.util.test", ":buildSrc:util:test");

    assertExternalProjectId("multiproject.app", ":app");
    assertExternalProjectId("multiproject.app.main", ":app:main");
    assertExternalProjectId("multiproject.app.test", ":app:test");

    assertExternalProjectId("multiproject.util", ":util");
    assertExternalProjectId("multiproject.util.main", ":util:main");
    assertExternalProjectId("multiproject.util.test", ":util:test");

    assertExternalProjectId("included-build", ":included-build");
    assertExternalProjectId("included-build.util", ":included-build:util");

    assertExternalProjectId("included-build.buildSrc", ":included-build:buildSrc");
    assertExternalProjectId("included-build.buildSrc.util", ":included-build:buildSrc:util");
    assertExternalProjectId("included-build.buildSrc.main", ":included-build:buildSrc:main");
    assertExternalProjectId("included-build.buildSrc.test", ":included-build:buildSrc:test");

    Map<String, ExternalProject> projectMap = getExternalProjectsMap();
    assertExternalProjectIds(projectMap, "multiproject", "multiproject:main", "multiproject:test");
    assertExternalProjectIds(projectMap, ":app", ":app:main", ":app:test");
    assertExternalProjectIds(projectMap, ":util", ":util:main", ":util:test");
    assertExternalProjectIds(projectMap, ":included-build", ArrayUtilRt.EMPTY_STRING_ARRAY);
    assertExternalProjectIds(projectMap, ":included-build:util", ArrayUtilRt.EMPTY_STRING_ARRAY);

    // Note, currently ExternalProject models are not exposed for "buildSrc" projects
  }

  @Test
  public void testSourceSetModuleNamesForDeduplicatedMainModule() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    IdeModifiableModelsProvider modelsProvider = ProjectDataManager.getInstance().createModifiableModelsProvider(importing.getProject());
    modelsProvider.newModule(importing.getProjectPath() + "/app.iml", JavaModuleType.getModuleType().getId());
    modelsProvider.newModule(importing.getProjectPath() + "/my_group.app.main.iml", JavaModuleType.getModuleType().getId());
    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(modelsProvider::commit));

    importing.createSettingsFile("rootProject.name = 'app'");
    importing.importProject("apply plugin: 'java'\n" +
                  "group = 'my_group'");

    importing.assertModules("app", "my_group.app.main",
                  "my_group.app", "my_group.app.main~1", "my_group.app.test");

    assertNull(ExternalSystemApiUtil.getExternalProjectPath(importing.getModule("app")));
    assertNull(ExternalSystemApiUtil.getExternalProjectPath(importing.getModule("my_group.app.main")));
    assertEquals(importing.getProjectPath(), ExternalSystemApiUtil.getExternalProjectPath(importing.getModule("my_group.app")));
    assertEquals(importing.getProjectPath(), ExternalSystemApiUtil.getExternalProjectPath(importing.getModule("my_group.app.main~1")));
    assertEquals(importing.getProjectPath(), ExternalSystemApiUtil.getExternalProjectPath(importing.getModule("my_group.app.test")));
  }

  @Test
  public void testImportingTasksWithSpaces() throws IOException {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.importProject("project.tasks.create('descriptive task name') {}");
    ExternalProjectInfo projectData =
      ProjectDataManager.getInstance().getExternalProjectData(importing.getProject(), GradleConstants.SYSTEM_ID, importing.getProjectPath());
    DataNode<ModuleData> moduleNode = ExternalSystemApiUtil.find(projectData.getExternalProjectStructure(), ProjectKeys.MODULE);
    Collection<DataNode<TaskData>> tasksNodes = ExternalSystemApiUtil.findAll(moduleNode, ProjectKeys.TASK);
    List<String> taskNames = ContainerUtil.map(tasksNodes, node -> node.getData().getName());
    assertThat(taskNames).containsOnlyOnce("\"descriptive task name\"");
  }

  @Test
  public void testImportProjectWithExistingFakeModule() throws IOException {
    GradleImportingTestFixture importing = importingFixture.get();
    // After first opening of the project, IJ creates a fake module at the project root
    EdtTestUtil.runInEdtAndWait(() -> {
      ApplicationManager.getApplication().runWriteAction(() -> {
        Module module = ModuleManager.getInstance(importing.getProject()).newModule(
          importing.getProjectPath() + "/" + "project" + ModuleFileType.DOT_DEFAULT_EXTENSION, JavaModuleType.getModuleType().getId());
        ModifiableRootModel modifiableModel = ModuleRootManager.getInstance(module).getModifiableModel();
        modifiableModel.addContentEntry(importing.getProjectRoot());
        modifiableModel.inheritSdk();
        modifiableModel.commit();
      });
    });

    Module module = ModuleManager.getInstance(importing.getProject()).findModuleByName("project");
    assertFalse(ExternalSystemApiUtil.isExternalSystemAwareModule(GradleConstants.SYSTEM_ID, module));

    importing.importProject("");

    Module moduleAfter = ModuleManager.getInstance(importing.getProject()).findModuleByName("project");
    assertTrue(ExternalSystemApiUtil.isExternalSystemAwareModule(GradleConstants.SYSTEM_ID, moduleAfter));
  }

  @Test
  public void testDotInModuleName() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(
      """
        rootProject.name='root.project'
        include ':child1'
        include ':child2'
        include ':child2:with.dot'
        """
    );

    importing.createProjectSubFile("build.gradle", "");
    importing.createProjectSubFile("child1/build.gradle", "");
    importing.createProjectSubFile("child2/build.gradle", "");
    importing.createProjectSubFile("child2/with.dot/build.gradle", "");

    importing.importProject();

    importing.assertModules("root_project",
                "root_project.child1",
                "root_project.child2",
                "root_project.child2.with_dot"
    );
  }

  @Test
  public void testProjectLibraryCoordinatesAreSet() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleJavaImportingTestFixture javaImporting = javaFixture.get();
    importing.importProject(importing.createBuildScriptBuilder()
                    .withJavaPlugin()
                    .withMavenCentral()
                    .addImplementationDependency("junit:junit:4.0")
                    .generate());

    javaImporting.assertProjectLibraryCoordinates("Gradle: junit:junit:4.0",
                                    "junit", "junit", "4.0");
  }

  @Test
  public void testJarManifestAutomaticModuleName() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.importProject(
      """
        apply plugin: 'java'
        tasks.named('jar') {
          manifest {
            attributes('Automatic-Module-Name': 'my.module.name')
          }
        }"""
    );

    var moduleEntity = WorkspaceModel.getInstance(importing.getProject()).getCurrentSnapshot().resolve(new ModuleId("project.main"));
    var javaSettings = JavaModuleSettingsKt.getJavaSettings(moduleEntity);
    var automaticModuleName = javaSettings.getManifestAttributes().get(PsiJavaModule.AUTO_MODULE_NAME);
    assertEquals("my.module.name", automaticModuleName);
  }

  @Test
  public void testJAnsiPropertyNotModified() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    String oldValue = System.getProperty("library.jansi.path");
    importing.importProject(importing.script(it -> it.withJavaPlugin()));
    String newValue = System.getProperty("library.jansi.path");
    assertEquals(oldValue, newValue, "The [library.jansi.path] should be preserved, but it has changed");
  }

  @Test
  @TargetVersions("7.6+")
  public void testJnaPropertyNotMaskedDuringImport() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    String key = "jna.boot.library.path";
    String sentinel = "/some/test/jna/path";
    String previousValue = SystemProperties.setProperty(key, sentinel);
    AtomicBoolean masked = new AtomicBoolean();
    AtomicBoolean importFinished = new AtomicBoolean();
    Thread watcher = new Thread(() -> {
      while (!importFinished.get()) {
        if (!sentinel.equals(System.getProperty(key))) {
          masked.set(true);
        }
        LockSupport.parkNanos(100_000);
      }
    }, "JNA property watcher");
    watcher.start();
    try {
      importing.importProject(importing.script(it -> it.withJavaPlugin()));
    }
    finally {
      importFinished.set(true);
      watcher.join();
      SystemProperties.setProperty(key, previousValue);
    }
    assertFalse(masked.get(), "The [jna.boot.library.path] must stay set while Gradle " + importing.getGradleVersion() + " imports the project");
  }

  @Test
  public void testJAnsiPropertyNotModifiedWhenSet() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    String sentinel = "/some/test/path";
    String previousValue = System.getProperty("library.jansi.path");
    System.setProperty("library.jansi.path", sentinel);
    try {
      importing.importProject(importing.script(it -> it.withJavaPlugin()));
      assertEquals(sentinel, System.getProperty("library.jansi.path"),
                   "The [library.jansi.path] should be preserved, but it has changed");
    }
    finally {
      if (previousValue != null) {
        System.setProperty("library.jansi.path", previousValue);
      }
      else {
        System.clearProperty("library.jansi.path");
      }
    }
  }

  private static void assertExternalProjectIds(Map<String, ExternalProject> projectMap, String projectId, String... sourceSetModulesIds) {
    ExternalProject externalProject = projectMap.get(projectId);
    assertEquals(projectId, externalProject.getId());
    List<String> actualSourceSetModulesIds = ContainerUtil.map(
      externalProject.getSourceSets().values(), sourceSet -> GradleProjectResolverUtil.getModuleId(externalProject, sourceSet));
    assertThat(actualSourceSetModulesIds).containsExactlyInAnyOrder(sourceSetModulesIds);
  }

  @NotNull
  private Map<String, ExternalProject> getExternalProjectsMap() {
    GradleImportingTestFixture importing = importingFixture.get();
    ExternalProject rootExternalProject = ExternalProjectDataCache.getInstance(importing.getProject()).getRootExternalProject(importing.getProjectPath());
    final Map<String, ExternalProject> externalProjectMap = new HashMap<>();
    if (rootExternalProject == null) return externalProjectMap;
    ArrayDeque<ExternalProject> queue = new ArrayDeque<>();
    queue.add(rootExternalProject);
    ExternalProject externalProject;
    while ((externalProject = queue.pollFirst()) != null) {
      queue.addAll(externalProject.getChildProjects().values());
      externalProjectMap.put(externalProject.getId(), externalProject);
    }
    return externalProjectMap;
  }

  private void assertExternalProjectId(String moduleName, String expectedId) {
    GradleImportingTestFixture importing = importingFixture.get();
    assertEquals(expectedId, ExternalSystemApiUtil.getExternalProjectId(importing.getModule(moduleName)));
  }
}