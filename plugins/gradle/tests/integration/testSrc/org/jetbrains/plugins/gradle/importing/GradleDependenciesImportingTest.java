// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing;

import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.process.ProcessOutputType;
import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource;
import com.intellij.gradle.testFramework.annotations.TargetJavaVersion;
import com.intellij.gradle.testFramework.annotations.TargetVersions;
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture;
import com.intellij.gradle.testFramework.importing.TestGradleBuildScriptBuilder;
import com.intellij.idea.TestFor;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.externalSystem.model.execution.ExternalSystemTaskExecutionSettings;
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId;
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationListener;
import com.intellij.openapi.externalSystem.service.execution.ProgressExecutionMode;
import com.intellij.openapi.externalSystem.service.notification.ExternalSystemProgressNotificationManager;
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil;
import com.intellij.openapi.externalSystem.util.task.TaskExecutionSpec;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.roots.DependencyScope;
import com.intellij.openapi.roots.JavadocOrderRootType;
import com.intellij.openapi.roots.LibraryOrderEntry;
import com.intellij.openapi.roots.ModuleOrderEntry;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.OrderRootType;
import com.intellij.openapi.roots.impl.libraries.LibraryEx;
import com.intellij.openapi.roots.libraries.Library;
import com.intellij.openapi.roots.libraries.LibraryTable;
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.backend.workspace.WorkspaceModel;
import com.intellij.platform.workspace.jps.entities.LibraryId;
import com.intellij.platform.workspace.jps.entities.LibraryTableId;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ArrayUtil;
import com.intellij.util.ArrayUtilRt;
import com.intellij.util.PathUtil;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.jps.util.JpsPathUtil;
import org.jetbrains.plugins.gradle.frameworkSupport.buildscript.GradleBuildScriptBuilderUtil;
import org.jetbrains.plugins.gradle.service.resolve.VersionCatalogsLocator;
import org.jetbrains.plugins.gradle.settings.GradleSystemSettings;
import org.jetbrains.plugins.gradle.util.GradleConstants;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.intellij.gradle.testFramework.GradleTestVersions.BASE_GRADLE_VERSION;
import static com.intellij.gradle.testFramework.importing.GradleImportingFixtures.gradleImportingFixture;
import static com.intellij.gradle.testFramework.importing.GradleImportingTestFixture.assertContain;
import static com.intellij.gradle.testFramework.util.GradleVersionAssertionUtilKt.GRADLE_ANT_INTEGRATION_DEPRECATED;
import static com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil.getExternalProjectId;
import static com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil.getExternalProjectPath;
import static com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil.getExternalProjectVersion;
import static com.intellij.openapi.util.text.StringUtil.capitalize;
import static com.intellij.openapi.util.text.StringUtil.endsWith;
import static com.intellij.openapi.util.text.StringUtil.join;
import static com.intellij.openapi.util.text.StringUtil.trimEnd;
import static com.intellij.openapi.util.text.StringUtil.trimStart;
import static com.intellij.util.containers.ContainerUtil.ar;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.jetbrains.plugins.gradle.service.project.GradleProjectResolverUtil.getSourceSetName;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Vladislav.Soroka
 */
@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
public class GradleDependenciesImportingTest {

  private final TestFixture<GradleImportingTestFixture> importingFixture;

  public GradleDependenciesImportingTest(String gradleVersion) {
    importingFixture = gradleImportingFixture(gradleVersion, options -> options.setConfigTransformer(this::appendPrintCompileDependenciesTasks));
  }

  private String appendPrintCompileDependenciesTasks(@NonNls String config) {
    boolean useConventions = importingFixture.get().isGradleOlderThan("8.2");
    config += "\n\n def useConventions = " + useConventions + "\n" + """
      allprojects {
        afterEvaluate {
          if((useConventions && convention.findPlugin(JavaPluginConvention) != null)
           || (!useConventions && extensions.findByType(JavaPluginExtension) != null)) {
            sourceSets.each { SourceSet sourceSet ->
              tasks.create(name: 'print'+ sourceSet.name.capitalize() +'CompileDependencies') {
                doLast { println sourceSet.compileClasspath.files.collect {it.name}.join(' ') }
              }
            }
          }
        }
      }
      """;
    return config;
  }

  @AfterEach
  public void tearDown() {
    GradleSystemSettings.getInstance().setDownloadSources(false);
  }

  protected void assertCompileClasspathOrdering(String moduleName) {
    assertCompileClasspathOrdering(moduleName, false);
  }

  protected void maybeAssertCompileClasspathOrderingWithEnabledClasspathPackaging(String moduleName) {
    assertCompileClasspathOrdering(moduleName, true);
  }

  private void assertCompileClasspathOrdering(String moduleName, boolean useCompileClasspathPackaging) {
    GradleImportingTestFixture importing = importingFixture.get();
    Module module = importing.getModule(moduleName);
    String sourceSetName = getSourceSetName(module);
    assertNotNull(sourceSetName, "Can not find the sourceSet for the module");

    ExternalSystemTaskExecutionSettings settings = new ExternalSystemTaskExecutionSettings();
    settings.setExternalProjectPath(getExternalProjectPath(module));
    String id = getExternalProjectId(module);
    String gradlePath = id.startsWith(":") ? trimEnd(trimEnd(id, sourceSetName), ":") : "";
    settings.setTaskNames(Collections.singletonList(gradlePath + ":print" + capitalize(sourceSetName) + "CompileDependencies"));
    settings.setExternalSystemIdString(GradleConstants.SYSTEM_ID.getId());
    settings.setScriptParameters("--quiet");

    if (useCompileClasspathPackaging) {
      // use jars instead of class folders for everything on the compile classpath
      // https://docs.gradle.org/current/userguide/java_library_plugin.html#sec:java_library_classes_usage
      settings.setVmOptions("-Dorg.gradle.java.compile-classpath-packaging=true");
    }
    ExternalSystemProgressNotificationManager notificationManager =
      ApplicationManager.getApplication().getService(ExternalSystemProgressNotificationManager.class);
    StringBuilder gradleClasspath = new StringBuilder();
    ExternalSystemTaskNotificationListener listener = new ExternalSystemTaskNotificationListener() {
      @Override
      public void onTaskOutput(@NotNull ExternalSystemTaskId id, @NotNull String text, @NotNull ProcessOutputType processOutputType) {
        if (!processOutputType.isStdout() || text.isBlank()) return;
        if (text.contains("Gradle Daemon")) return;
        gradleClasspath.append(text);
      }
    };
    notificationManager.addNotificationListener(listener);
    try {
      ExternalSystemUtil.runTask(settings, DefaultRunExecutor.EXECUTOR_ID, importing.getProject(), GradleConstants.SYSTEM_ID, null,
                                 ProgressExecutionMode.NO_PROGRESS_SYNC);
    }
    finally {
      notificationManager.removeNotificationListener(listener);
    }

    List<String> ideClasspath = new ArrayList<>();
    ModuleRootManager.getInstance(module).orderEntries().withoutSdk().withoutModuleSourceEntries().compileOnly().productionOnly().forEach(
      entry -> {
        if (entry instanceof ModuleOrderEntry) {
          Module moduleDep = ((ModuleOrderEntry)entry).getModule();
          String sourceSetDepName = getSourceSetName(moduleDep);
          // for simplicity, only project dependency on 'default' configuration allowed here
          assert "main".equals(sourceSetDepName);

          String gradleProjectDepName = trimStart(trimEnd(getExternalProjectId(moduleDep), ":main"), ":");
          String version = getExternalProjectVersion(moduleDep);
          version = "unspecified".equals(version) ? "" : "-" + version;
          ideClasspath.add(gradleProjectDepName + version + ".jar");
        }
        else {
          ideClasspath.add(entry.getFiles(OrderRootType.CLASSES)[0].getName());
        }
        return true;
      });

    assertEquals(join(ideClasspath, " "), gradleClasspath.toString().trim());
  }

  @Test
  public void testModuleDependencies() throws IOException {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("project1", "project2"));
    importing.createProjectSubFile("project1/build.gradle", importing.script(it -> it.withJavaPlugin()
      .addImplementationDependency(it.project(":"))));
    importing.createProjectSubFile("project2/build.gradle", importing.script(it -> it.withJavaPlugin()
      .addImplementationDependency(it.project(":project1"))));
    importing.importProject(importing.script(it -> it.withJavaPlugin()));

    importing.assertModules("project", "project.main", "project.test",
                  "project.project1", "project.project1.main", "project.project1.test",
                  "project.project2", "project.project2.main", "project.project2.test");

    importing.assertModuleModuleDeps("project.main");
    importing.assertModuleModuleDeps("project.test", "project.main");
    importing.assertModuleModuleDeps("project.project1.main", "project.main");
    importing.assertModuleModuleDeps("project.project1.test", "project.project1.main", "project.main");
    importing.assertModuleModuleDeps("project.project2.main", "project.project1.main", "project.main");
    importing.assertModuleModuleDeps("project.project2.test", "project.project2.main", "project.project1.main", "project.main");
  }

  @Test
  public void testDependencyScopeMerge() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("api", "impl"));

    importing.importProject(importing.script(it -> {
      it.allprojects(p -> {
          p.withJavaPlugin()
            .withMavenCentral();
        })
        .addImplementationDependency(it.project(":api"))
        .addTestImplementationDependency(it.project(":impl"))
        .addTestImplementationDependency("junit:junit:4.11")
        .addRuntimeOnlyDependency(it.project(":impl"));
    }));

    importing.assertModules("project", "project.main", "project.test",
                  "project.api", "project.api.main", "project.api.test",
                  "project.impl", "project.impl.main", "project.impl.test");
    importing.assertModuleModuleDepScope("project.test", "project.main", DependencyScope.COMPILE);
    importing.assertModuleModuleDepScope("project.api.test", "project.api.main", DependencyScope.COMPILE);
    importing.assertModuleModuleDepScope("project.impl.test", "project.impl.main", DependencyScope.COMPILE);

    importing.assertModuleModuleDepScope("project.main", "project.api.main", DependencyScope.COMPILE);

    importing.assertModuleModuleDepScope("project.main", "project.impl.main", DependencyScope.RUNTIME);
    importing.assertModuleModuleDepScope("project.test", "project.impl.main", DependencyScope.COMPILE);

    importing.assertModuleLibDepScope("project.test", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.test", "Gradle: junit:junit:4.11", DependencyScope.COMPILE);

    assertCompileClasspathOrdering("project.main");

    importing.importProjectUsingSingeModulePerGradleProject();
    importing.assertModules("project", "project.api", "project.impl");

    importing.assertModuleModuleDepScope("project", "project.impl", DependencyScope.RUNTIME, DependencyScope.TEST);

    importing.assertModuleLibDepScope("project", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.TEST);
    importing.assertModuleLibDepScope("project", "Gradle: junit:junit:4.11", DependencyScope.TEST);
  }

  @Test
  @TargetVersions(BASE_GRADLE_VERSION)
  public void testSetExternalSourceForExistingLibrary() throws IOException {
    GradleImportingTestFixture importing = importingFixture.get();
    String libraryName = "Gradle: junit:junit:" + GradleBuildScriptBuilderUtil.getJunit4Version();
    WriteAction.runAndWait(() -> {
      LibraryTable.ModifiableModel model = LibraryTablesRegistrar.getInstance().getLibraryTable(importing.getProject()).getModifiableModel();
      model.createLibrary(libraryName);
      model.commit();
    });

    importing.importProject(importing.createBuildScriptBuilder()
                    .withJavaPlugin()
                    .withJUnit4()
                    .generate());
    importing.assertModules("project", "project.main", "project.test");
    Library library = assertSingleLibraryOrderEntry("project.test", libraryName).getLibrary();
    assertNotNull(library);
    assertNotNull(library.getExternalSource());
  }

  @Test
  @TargetVersions("<=6.9.x")
  public void testTransitiveNonTransitiveDependencyScopeMerge() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("project1", "project2"));

    importing.importProject(
      importing.createBuildScriptBuilder()
        .subprojects(it -> {
          it.withJavaPlugin()
            .withMavenCentral();
        })
        .project(":project1", it -> {
          it.addImplementationDependency("junit:junit:4.11");
        })
        .project(":project2", it -> {
          it.addPostfix("""
                            dependencies.ext.strict = { projectPath ->
                            dependencies.implementation dependencies.project(path: projectPath, transitive: false)
                            dependencies.runtimeOnly dependencies.project(path: projectPath, transitive: true)
                            dependencies.testRuntimeOnly dependencies.project(path: projectPath, transitive: true)
                          }
                          
                          dependencies {
                            strict ':project1'
                          }
                          """);
        })
        .generate()
    );

    importing.assertModules("project",
                  "project.project1", "project.project1.main", "project.project1.test",
                  "project.project2", "project.project2.main", "project.project2.test");

    importing.assertModuleModuleDeps("project.project2.main", "project.project1.main");
    importing.assertModuleModuleDepScope("project.project2.main", "project.project1.main", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.project2.main", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.RUNTIME);
    importing.assertModuleLibDepScope("project.project2.main", "Gradle: junit:junit:4.11", DependencyScope.RUNTIME);

    importing.importProjectUsingSingeModulePerGradleProject();
    importing.assertModules("project", "project.project1", "project.project2");
    importing.assertMergedModuleCompileModuleDepScope("project.project2", "project.project1");
    importing.assertModuleLibDepScope("project.project2", "Gradle: org.hamcrest:hamcrest-core:1.3",
                            ar(DependencyScope.RUNTIME, DependencyScope.TEST));
    importing.assertModuleLibDepScope("project.project2", "Gradle: junit:junit:4.11",
                            ar(DependencyScope.RUNTIME, DependencyScope.TEST));
  }

  @Test
  public void testProvidedDependencyScopeMerge() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("web", "user"));

    importing.importProject(
      importing.createBuildScriptBuilder()
        .subprojects(it -> {
          it
            .withMavenCentral()
            .withJavaPlugin()
            .addPostfix("configurations { provided }");
        })
        .project(":web", it -> {
          it.addDependency("provided", "junit:junit:4.11");
        })
        .project(":user", it -> {
          it
            .applyPlugin("war")
            .addImplementationDependency(it.project(":web"))
            .addDependency("providedCompile", it.project(":web", "provided"));
        })
        .generate()
    );

    importing.assertModules("project",
                  "project.web", "project.web.main", "project.web.test",
                  "project.user", "project.user.main", "project.user.test");

    importing.assertModuleLibDeps("project.web");
    importing.assertModuleLibDeps("project.web.main");
    importing.assertModuleLibDeps("project.web.test");

    importing.assertModuleModuleDeps("project.user.main", "project.web.main");
    importing.assertModuleModuleDepScope("project.user.main", "project.web.main", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.user.main", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.PROVIDED);
    importing.assertModuleLibDepScope("project.user.main", "Gradle: junit:junit:4.11", DependencyScope.PROVIDED);

    importing.createProjectSubDirs("web", "user");
    assertCompileClasspathOrdering("project.user.main");
  }

  @Test
  public void testCustomSourceSetsDependencies() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("api", "impl"));

    importing.importProject(importing.script(it -> {
      it.allprojects(p -> {
          p.withJavaPlugin()
            .withMavenCentral();
        })
        .project("impl", p -> {
          p.addPrefix("sourceSets {",
                      "  myCustomSourceSet",
                      "  myAnotherSourceSet",
                      "}")
            .addImplementationDependency(it.code("sourceSets.main.output"), "myCustomSourceSet")
            .addImplementationDependency(it.project(":api"), "myCustomSourceSet")
            .addRuntimeOnlyDependency("junit:junit:4.11", "myCustomSourceSet");
        });
    }));

    importing.assertModules("project", "project.main", "project.test",
                  "project.api", "project.api.main", "project.api.test",
                  "project.impl", "project.impl.main", "project.impl.test",
                  "project.impl.myCustomSourceSet", "project.impl.myAnotherSourceSet");

    importing.assertModuleModuleDepScope("project.test", "project.main", DependencyScope.COMPILE);
    importing.assertModuleModuleDepScope("project.api.test", "project.api.main", DependencyScope.COMPILE);
    importing.assertModuleModuleDepScope("project.impl.test", "project.impl.main", DependencyScope.COMPILE);

    importing.assertModuleModuleDepScope("project.impl.myCustomSourceSet", "project.impl.main", DependencyScope.COMPILE);
    importing.assertModuleModuleDepScope("project.impl.myCustomSourceSet", "project.api.main", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.impl.myCustomSourceSet", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.RUNTIME);
    importing.assertModuleLibDepScope("project.impl.myCustomSourceSet", "Gradle: junit:junit:4.11", DependencyScope.RUNTIME);
  }

  @Test
  public void testDependencyWithDifferentClassifiers() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    final VirtualFile depJar = importing.createProjectJarSubFile("lib/dep/dep/1.0/dep-1.0.jar");
    final VirtualFile depTestsJar = importing.createProjectJarSubFile("lib/dep/dep/1.0/dep-1.0-tests.jar");
    final VirtualFile depNonJar = importing.createProjectSubFile("lib/dep/dep/1.0/dep-1.0.someExt");

    importing.createProjectSubFile("lib/dep/dep/1.0/dep-1.0.pom", """
      <?xml version="1.0" encoding="UTF-8"?>
      <project
        xmlns="http://maven.apache.org/POM/4.0.0"
        xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
        xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 http://maven.apache.org/maven-v4_0_0.xsd">
        <groupId>dep</groupId>
        <artifactId>dep</artifactId>
        <version>1.0</version>
      
      </project>
      """);
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .addRepository("maven { url = file('lib') }")
        .addImplementationDependency("dep:dep:1.0")
        .addTestImplementationDependency("dep:dep:1.0:tests")
        .addRuntimeOnlyDependency("dep:dep:1.0@someExt")
        .generate()
    );

    importing.assertModules("project", "project.main", "project.test");

    importing.assertModuleModuleDepScope("project.test", "project.main", DependencyScope.COMPILE);

    final String depName = "Gradle: dep:dep:1.0";
    importing.assertModuleLibDep("project.main", depName, depJar.getUrl());
    importing.assertModuleLibDepScope("project.main", depName, DependencyScope.COMPILE);
    importing.assertModuleLibDep("project.test", depName, depJar.getUrl());
    importing.assertModuleLibDepScope("project.test", depName, DependencyScope.COMPILE);

    final String depTestsName = "Gradle: dep:dep:tests:1.0";
    importing.assertModuleLibDep("project.test", depTestsName, depTestsJar.getUrl());
    importing.assertModuleLibDepScope("project.test", depTestsName, DependencyScope.COMPILE);

    final String depNonJarName = "Gradle: dep:dep:someExt:1.0";
    importing.assertModuleLibDep("project.main", depNonJarName, depNonJar.getUrl());
    importing.assertModuleLibDepScope("project.main", depNonJarName, DependencyScope.RUNTIME);
    importing.assertModuleLibDep("project.test", depNonJarName, depNonJar.getUrl());
    importing.assertModuleLibDepScope("project.test", depNonJarName, DependencyScope.RUNTIME);

    importing.importProjectUsingSingeModulePerGradleProject();
    importing.assertModules("project");

    importing.assertModuleLibDep("project", depName, depJar.getUrl());
    importing.assertMergedModuleCompileLibDepScope("project", depName);

    importing.assertModuleLibDep("project", "Gradle: dep:dep:1.0:tests", depTestsJar.getUrl());
    importing.assertModuleLibDepScope("project", "Gradle: dep:dep:1.0:tests", DependencyScope.TEST);

    importing.assertModuleLibDep("project", "Gradle: dep:dep:1.0:someExt", depNonJar.getUrl());
    importing.assertModuleLibDepScope("project", "Gradle: dep:dep:1.0:someExt", DependencyScope.RUNTIME, DependencyScope.TEST);
  }


  @Test
  public void testGlobalFileDepsImportedAsProjectLibraries() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    final VirtualFile depJar = importing.createProjectJarSubFile("lib/dep.jar");
    final VirtualFile dep2Jar = importing.createProjectJarSubFile("lib_other/dep.jar");
    importing.createSettingsFile(importing.including("p1", "p2"));

    importing.importProjectUsingSingeModulePerGradleProject(
      importing.createBuildScriptBuilder()
        .allprojects(p -> {
          p
            .withJavaPlugin()
            .addImplementationDependency(p.code("rootProject.files('lib/dep.jar', 'lib_other/dep.jar')"));
        })
        .generate());

    importing.assertModules("project", "project.p1", "project.p2");
    Set<Library> libs = new HashSet<>();
    final List<LibraryOrderEntry> moduleLibDeps = importing.getModuleLibDeps("project.p1", "Gradle: dep");
    moduleLibDeps.addAll(importing.getModuleLibDeps("project.p1", "Gradle: dep_1"));
    moduleLibDeps.addAll(importing.getModuleLibDeps("project.p2", "Gradle: dep"));
    moduleLibDeps.addAll(importing.getModuleLibDeps("project.p2", "Gradle: dep_1"));
    for (LibraryOrderEntry libDep : moduleLibDeps) {
      libs.add(libDep.getLibrary());
      assertFalse(libDep.isModuleLevel(), "Dependency be project level: " + libDep);
    }

    importing.assertProjectLibraries("Gradle: dep", "Gradle: dep_1");
    assertEquals(2, libs.size(), "No duplicates of libraries are expected");
    assertContain(ContainerUtil.map(libs, l -> l.getUrls(OrderRootType.CLASSES)[0]), depJar.getUrl(), dep2Jar.getUrl());
  }

  @Test
  public void testLocalFileDepsImportedAsModuleLibraries() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    final VirtualFile depP1Jar = importing.createProjectJarSubFile("p1/lib/dep.jar");
    final VirtualFile depP2Jar = importing.createProjectJarSubFile("p2/lib/dep.jar");
    importing.createSettingsFile(importing.including("p1", "p2"));

    importing.importProjectUsingSingeModulePerGradleProject(importing.createBuildScriptBuilder()
                                                    .allprojects(p -> {
                                                      p
                                                        .withJavaPlugin()
                                                        .addImplementationDependency(p.code("files('lib/dep.jar')"));
                                                    })
                                                    .generate());

    importing.assertModules("project", "project.p1", "project.p2");

    final List<LibraryOrderEntry> moduleLibDepsP1 = importing.getModuleLibDeps("project.p1", "Gradle: dep");
    for (LibraryOrderEntry libDep : moduleLibDepsP1) {
      assertTrue(libDep.isModuleLevel(), "Dependency must be module level: " + libDep.toString());
      assertEquals(depP1Jar.getUrl(), libDep.getLibrary().getUrls(OrderRootType.CLASSES)[0], "Wrong library dependency");
    }

    final List<LibraryOrderEntry> moduleLibDepsP2 = importing.getModuleLibDeps("project.p2", "Gradle: dep");
    for (LibraryOrderEntry libDep : moduleLibDepsP2) {
      assertTrue(libDep.isModuleLevel(), "Dependency must be module level: " + libDep.toString());
      assertEquals(depP2Jar.getUrl(), libDep.getLibrary().getUrls(OrderRootType.CLASSES)[0], "Wrong library dependency");
    }
  }

  @Test
  public void testLocalFileDepsImportedAsProjectLibraries_existingPath() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    Registry.get("gradle.phased.sync.bridge.disabled").setValue(true, importing.getTestRootDisposable());

    var jarPath = "deps/dep.jar";
    importing.createProjectJarSubFile(jarPath);
    var expectedPath = JpsPathUtil.getLibraryRootUrl(importing.getProjectPath(jarPath));

    String config = importing.createBuildScriptBuilder()
      .allprojects(p -> {
        p
          .withJavaPlugin()
          .addImplementationDependency(p.code("files('" + jarPath + "')"));
      })
      .generate();

    importing.importProject(config);

    importing.assertModules("project", "project.main", "project.test");

    var moduleLibDeps = importing.getModuleLibDeps("project.main", "Gradle: dep.jar");
    assertEquals(1, moduleLibDeps.size(), "Should have a single library dependency");

    var libDep = moduleLibDeps.getFirst();
    assertFalse(libDep.isModuleLevel(), "Dependency must be project level: " + libDep.toString());
    assertEquals(expectedPath, libDep.getLibrary().getUrls(OrderRootType.CLASSES)[0], "URLs must be in the correct format");

    // Try another import attempt and make sure it doesn't throw anything
    importing.importProject();
    importing.assertModules("project", "project.main", "project.test");

    moduleLibDeps = importing.getModuleLibDeps("project.main", "Gradle: dep.jar");
    assertEquals(1, moduleLibDeps.size(), "Should have a single library dependency");

    libDep = moduleLibDeps.getFirst();
    assertFalse(libDep.isModuleLevel(), "Dependency must be project level: " + libDep.toString());
    assertEquals(expectedPath, libDep.getLibrary().getUrls(OrderRootType.CLASSES)[0], "URLs must be in the correct format");

    // Try another import attempt and make sure it doesn't throw anything
    importing.importProject();
    importing.assertModules("project", "project.main", "project.test");

    moduleLibDeps = importing.getModuleLibDeps("project.main", "Gradle: dep.jar");
    assertEquals(1, moduleLibDeps.size(), "Should have a single library dependency");

    libDep = moduleLibDeps.getFirst();
    assertFalse(libDep.isModuleLevel(), "Dependency must be project level: " + libDep.toString());
    assertEquals(expectedPath, libDep.getLibrary().getUrls(OrderRootType.CLASSES)[0], "URLs must be in the correct format");
  }

  @Test
  public void testLocalFileDepsImportedAsProjectLibraries_nonExistentPath() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    Registry.get("gradle.phased.sync.bridge.disabled").setValue(true, importing.getTestRootDisposable());

    var jarPath = "deps/dep.jar";
    var expectedPath = JpsPathUtil.getLibraryRootUrl(importing.getProjectPath(jarPath));
    var expectedLibraryId = new LibraryId("Gradle: dep.jar", LibraryTableId.ProjectLibraryTableId.INSTANCE);


    String config = importing.createBuildScriptBuilder()
      .allprojects(p -> {
        p
          .withJavaPlugin()
          .addImplementationDependency(p.code("files('" + jarPath + "')"));
      })
      .generate();

    importing.importProject(config);

    importing.assertModules("project", "project.main", "project.test");

    var moduleLibDeps = importing.getModuleLibDeps("project.main", "Gradle: dep.jar");
    assertEquals(1, moduleLibDeps.size(), "Should have a single library dependency");

    var libDep = moduleLibDeps.getFirst();
    assertFalse(libDep.isModuleLevel(), "Dependency must be project level: " + libDep.toString());
    assertEquals(expectedPath, libDep.getLibrary().getUrls(OrderRootType.CLASSES)[0], "URLs must be in the correct format");

    var libraryEntity = WorkspaceModel.getInstance(importing.getProject()).getCurrentSnapshot().resolve(expectedLibraryId);
    assertNotNull(libraryEntity, "Library entity must exists");

    // Try another import attempt and make sure it doesn't throw anything
    importing.importProject();
    importing.assertModules("project", "project.main", "project.test");

    moduleLibDeps = importing.getModuleLibDeps("project.main", "Gradle: dep.jar");
    assertEquals(1, moduleLibDeps.size(), "Should have a single library dependency");

    libDep = moduleLibDeps.getFirst();
    assertFalse(libDep.isModuleLevel(), "Dependency must be project level: " + libDep.toString());
    assertEquals(expectedPath, libDep.getLibrary().getUrls(OrderRootType.CLASSES)[0], "URLs must be in the correct format");

    libraryEntity = WorkspaceModel.getInstance(importing.getProject()).getCurrentSnapshot().resolve(expectedLibraryId);
    assertNotNull(libraryEntity, "Library entity must exists");
  }

  @Test
  public void testLocalFileDepsImportedWithDuplicatedName() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    String config = importing.createBuildScriptBuilder()
      .allprojects(p -> {
        p
          .withJavaPlugin()
          .addImplementationDependency(p.code("files('deps/dep.jar')"))
          .addImplementationDependency(p.code("files('deps2/dep.jar')"));
      })
      .generate();

    importing.importProject(config);

    importing.assertModules("project", "project.main", "project.test");

    Map<String, LibraryOrderEntry> libraries = Arrays.stream(importing.getRootManager("project.main").getOrderEntries())
      .filter(it -> it instanceof LibraryOrderEntry)
      .map(it -> (LibraryOrderEntry)it)
      .collect(Collectors.toMap(it -> it.getLibraryName(), Function.identity()));

    assertEquals(2, libraries.size());
    for (LibraryOrderEntry value : libraries.values()) {
      assertTrue(value.getLibraryName().contains("Gradle: dep.jar"));
      assertFalse(value.isModuleLevel());
    }
  }

  @Test
  public void testProjectWithUnresolvedDependency() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    final VirtualFile depJar = importing.createProjectJarSubFile("lib/dep/dep/1.0/dep-1.0.jar");
    importing.createProjectSubFile("lib/dep/dep/1.0/dep-1.0.pom", """
      <?xml version="1.0" encoding="UTF-8"?>
      <project
        xmlns="http://maven.apache.org/POM/4.0.0"
        xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
        xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 http://maven.apache.org/maven-v4_0_0.xsd">
        <groupId>dep</groupId>
        <artifactId>dep</artifactId>
        <version>1.0</version>
      
      </project>
      """);
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .addRepository("maven { url = file('lib') }")
        .addImplementationDependency("dep:dep:1.0")
        .addImplementationDependency("some:unresolvable-lib:0.1")
        .generate()
    );

    importing.assertModules("project", "project.main", "project.test");

    final String depName = "Gradle: dep:dep:1.0";
    importing.assertModuleLibDep("project.main", depName, depJar.getUrl());
    importing.assertModuleLibDepScope("project.main", depName, DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.main", "Gradle: some:unresolvable-lib:0.1", DependencyScope.COMPILE);

    List<LibraryOrderEntry> unresolvableDep = importing.getModuleLibDeps("project.main", "Gradle: some:unresolvable-lib:0.1");
    assertEquals(1, unresolvableDep.size());
    LibraryOrderEntry unresolvableEntry = unresolvableDep.iterator().next();
    assertEquals(DependencyScope.COMPILE, unresolvableEntry.getScope());
    assertThat(unresolvableEntry.getRootUrls(OrderRootType.CLASSES)).isEmpty();

    importing.assertModuleLibDep("project.test", depName, depJar.getUrl());
    importing.assertModuleLibDepScope("project.test", depName, DependencyScope.COMPILE);

    importing.importProjectUsingSingeModulePerGradleProject();
    importing.assertModules("project");

    importing.assertModuleLibDep("project", depName, depJar.getUrl());
    importing.assertMergedModuleCompileLibDepScope("project", depName);
    importing.assertMergedModuleCompileLibDepScope("project", "Gradle: some:unresolvable-lib:0.1");

    unresolvableDep = importing.getModuleLibDeps("project", "Gradle: some:unresolvable-lib:0.1");
    assertEquals(1, unresolvableDep.size());
    unresolvableEntry = unresolvableDep.iterator().next();
    assertTrue(unresolvableEntry.isModuleLevel());
    assertEquals(DependencyScope.COMPILE, unresolvableEntry.getScope());
    assertThat(unresolvableEntry.getRootUrls(OrderRootType.CLASSES)).isEmpty();
  }

  @Test
  public void testSourceSetOutputDirsAsArtifactDependencies() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile("""
                         rootProject.name = 'server'
                         """ + importing.including("api", "modules:X", "modules:Y"));
    importing.importProject(
      "configure(subprojects - project(':modules')) {\n" +
      "    group = 'server'\n" +
      "    version = '1.0-SNAPSHOT'\n" +
      "    apply plugin: 'java'\n" +
      (importing.isGradleAtLeast("8.2")
       ? "  java { sourceCompatibility = 1.8 }\n"
       : "    sourceCompatibility = 1.8\n") +
      "}\n" +
      "\n" +
      "project(':api') {\n" +
      "    sourceSets {\n" +
      "        webapp\n" +
      "    }\n" +
      "    configurations {\n" +
      "        webappConf {\n" +
      "            afterEvaluate {\n" +
      "                sourceSets.webapp.output.each {\n" +
      "                    outgoing.artifact(it) {\n" +
      "                        builtBy(sourceSets.webapp.output)\n" +
      "                    }\n" +
      "                }\n" +
      "            }\n" +
      "        }\n" +
      "    }\n" +
      "}\n" +
      "\n" +
      "def webProjects = [project(':modules:X'), project(':modules:Y')]\n" +
      "configure(webProjects) {\n" +
      "    dependencies {\n" +
      "        implementation project(path: ':api', configuration: 'webappConf')\n" +
      "    }\n" +
      "}"
    );

    importing.assertModules("server", "server.modules",
                  "server.modules.X", "server.modules.X.main", "server.modules.X.test",
                  "server.modules.Y", "server.modules.Y.main", "server.modules.Y.test",
                  "server.api", "server.api.main", "server.api.test", "server.api.webapp");

    importing.assertModuleModuleDeps("server.modules.X.main", "server.api.webapp");
    importing.assertModuleModuleDepScope("server.modules.X.main", "server.api.webapp", DependencyScope.COMPILE);

    importing.assertModuleModuleDeps("server.modules.Y.main", "server.api.webapp");
    importing.assertModuleModuleDepScope("server.modules.Y.main", "server.api.webapp", DependencyScope.COMPILE);
  }

  @Test
  public void testSourceSetOutputDirsAsRuntimeDependencies() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.importProject(
      "apply plugin: 'java'\n" +
      "sourceSets.main.output.dir file(\"$buildDir/generated-resources/main\")"
    );

    importing.assertModules("project", "project.main", "project.test");
    final String path = importing.path("build/generated-resources/main");
    final String depName = PathUtil.toPresentableUrl(path);
    String root = "file://" + path;
    importing.assertModuleLibDep("project.main", depName, root);
    importing.assertModuleLibDepScope("project.main", depName, DependencyScope.RUNTIME);

    String[] excludedRoots = new String[]{root};
    assertLibraryExcludedRoots("project.main", depName, excludedRoots);
    assertLibraryExcludedRoots("project.test", depName, excludedRoots);

    VirtualFile depJar = importing.createProjectJarSubFile("lib/dep.jar");
    TestGradleBuildScriptBuilder builder = importing.createBuildScriptBuilder();
    importing.importProject(
      builder.withJavaPlugin()
        .withMavenCentral()
        .addPrefix("sourceSets.main.output.dir file(\"$buildDir/generated-resources/main\")")
        .addRuntimeOnlyDependency("junit:junit:4.11")
        .addRuntimeOnlyDependency(builder.code("files('lib/dep.jar')"))
        .generate()
    );

    assertLibraryExcludedRoots("project.main", depName, excludedRoots);
    assertLibraryExcludedRoots("project.test", depName, excludedRoots);
    assertLibraryExcludedRoots("project.main", importing.convertToLibraryName(depJar), ArrayUtil.EMPTY_STRING_ARRAY);
    assertLibraryExcludedRoots("project.main", "Gradle: junit:junit:4.11", ArrayUtil.EMPTY_STRING_ARRAY);
  }

  private void assertLibraryExcludedRoots(String moduleName, String depName, String... roots) {
    GradleImportingTestFixture importing = importingFixture.get();
    List<LibraryOrderEntry> deps = importing.getModuleLibDeps(moduleName, depName);
    assertThat(deps).hasSize(1);
    LibraryEx library = (LibraryEx)deps.get(0).getLibrary();

    assertThat(library.getUrls(OrderRootType.CLASSES)).hasSize(1);

    String[] excludedRootUrls = library.getExcludedRootUrls();
    assertThat(excludedRootUrls).containsExactly(roots);
  }

  @Test
  public void testSourceSetOutputDirsAsRuntimeDependenciesOfDependantModules() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("projectA", "projectB", "projectC"));
    importing.importProject(
      importing.createBuildScriptBuilder()
        .project(":projectA", it -> {
          it
            .withJavaPlugin()
            .addPostfix("sourceSets.main.output.dir file(\"$buildDir/generated-resources/main\")");
        })
        .project(":projectB", it -> {
          it
            .withJavaPlugin()
            .addImplementationDependency(it.project(":projectA"));
        })
        .project(":projectC", it -> {
          it
            .withJavaPlugin()
            .addRuntimeOnlyDependency(it.project(":projectB"));
        })
        .generate()
    );

    importing.assertModules("project",
                  "project.projectA", "project.projectA.main", "project.projectA.test",
                  "project.projectB", "project.projectB.main", "project.projectB.test",
                  "project.projectC", "project.projectC.main", "project.projectC.test");

    importing.assertModuleModuleDepScope("project.projectB.main", "project.projectA.main", DependencyScope.COMPILE);
    importing.assertModuleModuleDepScope("project.projectC.main", "project.projectA.main", DependencyScope.RUNTIME);
    importing.assertModuleModuleDepScope("project.projectC.main", "project.projectB.main", DependencyScope.RUNTIME);

    final String path = importing.path("projectA/build/generated-resources/main");
    final String classesPath = "file://" + path;
    final String depName = PathUtil.toPresentableUrl(path);
    importing.assertModuleLibDep("project.projectA.main", depName, classesPath);
    importing.assertModuleLibDepScope("project.projectA.main", depName, DependencyScope.RUNTIME);
    importing.assertModuleLibDep("project.projectB.main", depName, classesPath);
    importing.assertModuleLibDepScope("project.projectB.main", depName, DependencyScope.RUNTIME);
    importing.assertModuleLibDep("project.projectC.main", depName, classesPath);
    importing.assertModuleLibDepScope("project.projectC.main", depName, DependencyScope.RUNTIME);
  }

  @Test
  public void testSourceSetOutputDirsAsDependenciesOfDependantModules() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("projectA", "projectB", "projectC"));
    importing.importProject(
      """
        subprojects {\s
            apply plugin: "java"\s
        }
        project(':projectA') {
          sourceSets.main.output.dir file('generated/projectA')
        }
        project(':projectB') {
          sourceSets.main.output.dir file('generated/projectB')
          dependencies {
            implementation project(':projectA')
          }
        }
        project(':projectC') {
          dependencies {
            implementation project(':projectB')
          }
        }"""
    );

    importing.assertModules("project",
                  "project.projectA", "project.projectA.main", "project.projectA.test",
                  "project.projectB", "project.projectB.main", "project.projectB.test",
                  "project.projectC", "project.projectC.main", "project.projectC.test");

    importing.assertModuleModuleDepScope("project.projectB.main", "project.projectA.main", DependencyScope.COMPILE);
    importing.assertModuleModuleDepScope("project.projectC.main", "project.projectA.main", DependencyScope.RUNTIME);
    importing.assertModuleModuleDepScope("project.projectC.main", "project.projectB.main", DependencyScope.COMPILE);

    final String pathA =
      FileUtil.toSystemIndependentName(new File(importing.getProjectPath(), "projectA/generated/projectA").getAbsolutePath());
    final String classesPathA = "file://" + pathA;
    final String depNameA = PathUtil.toPresentableUrl(pathA);

    final String pathB =
      FileUtil.toSystemIndependentName(new File(importing.getProjectPath(), "projectB/generated/projectB").getAbsolutePath());
    final String classesPathB = "file://" + pathB;
    final String depNameB = PathUtil.toPresentableUrl(pathB);

    importing.assertModuleLibDep("project.projectA.main", depNameA, classesPathA);
    importing.assertModuleLibDepScope("project.projectA.main", depNameA, DependencyScope.RUNTIME);

    importing.assertModuleLibDep("project.projectB.main", depNameA, classesPathA);
    importing.assertModuleLibDepScope("project.projectB.main", depNameA, DependencyScope.RUNTIME);
    importing.assertModuleLibDep("project.projectB.main", depNameB, classesPathB);
    importing.assertModuleLibDepScope("project.projectB.main", depNameB, DependencyScope.RUNTIME);

    importing.assertModuleLibDep("project.projectC.main", depNameA, classesPathA);
    importing.assertModuleLibDepScope("project.projectC.main", depNameA, DependencyScope.RUNTIME);
    importing.assertModuleLibDep("project.projectC.main", depNameB, classesPathB);
    importing.assertModuleLibDepScope("project.projectC.main", depNameB, DependencyScope.RUNTIME);
  }

  @Test
  public void testProjectArtifactDependencyInTestAndArchivesConfigurations() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("api", "impl"));

    importing.importProject(
      importing.createBuildScriptBuilder()
        .allprojects(TestGradleBuildScriptBuilder::withJavaPlugin)
        .project(":api", it -> {
          it
            .addPostfix("configurations { tests }")
            .withTask("testJar", "Jar", task -> {
              task.code("dependsOn testClasses");
              if (importing.isGradleAtLeast("8.2")) {
                task.code("archiveBaseName = \"${project.base.archivesName}-tests\"");
              }
              else {
                task.code("archiveBaseName = \"${project.archivesBaseName}-tests\"");
              }
              task.code("archiveClassifier = 'test'");
              task.code("from sourceSets.test.output");
              return null;
            })
            .addPostfix("artifacts { tests testJar }")
            .addPostfix("assemble.dependsOn(testJar)")
            .addTestImplementationDependency("junit:junit:4.11");
        })
        .project(":impl", it -> {
          it.addTestImplementationDependency(it.project(":api", "tests"));
        })
        .generate()
    );

    importing.assertModules("project", "project.main", "project.test",
                  "project.api", "project.api.main", "project.api.test",
                  "project.impl", "project.impl.main", "project.impl.test");

    importing.assertModuleModuleDepScope("project.test", "project.main", DependencyScope.COMPILE);
    importing.assertProductionOnTestDependencies("project.test", ArrayUtilRt.EMPTY_STRING_ARRAY);

    importing.assertModuleModuleDepScope("project.api.test", "project.api.main", DependencyScope.COMPILE);
    importing.assertProductionOnTestDependencies("project.api.test", ArrayUtilRt.EMPTY_STRING_ARRAY);

    importing.assertModuleModuleDepScope("project.impl.test", "project.impl.main", DependencyScope.COMPILE);
    importing.assertModuleModuleDepScope("project.impl.test", "project.api.test", DependencyScope.COMPILE);
    importing.assertProductionOnTestDependencies("project.impl.test", "project.api.test");

    importing.assertModuleModuleDeps("project.impl.main", ArrayUtilRt.EMPTY_STRING_ARRAY);

    importing.importProjectUsingSingeModulePerGradleProject();
    importing.assertModules("project", "project.api", "project.impl");

    importing.assertModuleModuleDepScope("project.impl", "project.api", DependencyScope.TEST);
  }

  @Test
  public void testCustomSourceSetOnTestFixtureDependency() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("common", "consumer"));
    importing.createProjectSubFile("common/build.gradle", importing.createBuildScriptBuilder()
      .withPlugin("java-library")
      .withPlugin("java-test-fixtures")
      .generate());

    importing.createProjectSubFile("consumer/build.gradle", importing.createBuildScriptBuilder()
      .withPlugin("java-library")
      .withPlugin("java-test-fixtures")
      .addPostfix("""
                    sourceSets { customTest }
                    dependencies {
                      customTestImplementation(testFixtures(project(':common')))
                    }
                    """)
      .generate());

    importing.importProject();

    importing.assertModules("project",
                  "project.common", "project.common.main", "project.common.test", "project.common.testFixtures",
                  "project.consumer", "project.consumer.main", "project.consumer.test", "project.consumer.testFixtures",
                  "project.consumer.customTest");
    importing.assertProductionOnTestDependencies("project.consumer.customTest", "project.common.testFixtures");
  }


  @Test
  public void testProjectDependencyOnCustomArtifacts() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("api", "impl"));
    String archiveBaseName = (importing.isGradleOlderThan("7.0") ? "baseName" : "archiveBaseName") + " = 'my-archive'\n";

    importing.importProject(
      importing.createBuildScriptBuilder()
        .allprojects(TestGradleBuildScriptBuilder::withJavaPlugin)
        .project(":api", it -> {
          it
            .addPostfix("""
                          configurations { myConfig }
                          sourceSets { mySourceSet }
                          tasks.create("myJar", Jar) {
                            dependsOn compileMySourceSetJava
                          """ + archiveBaseName + """
                            from sourceSets.mySourceSet.output
                          }
                          artifacts { myConfig myJar }
                          """);
        })
        .project(":impl", it -> {
          it.addImplementationDependency(it.project(":api", "myConfig"));
        })
        .generate()
    );

    importing.assertModules("project", "project.main", "project.test",
                  "project.api", "project.api.main", "project.api.test", "project.api.mySourceSet",
                  "project.impl", "project.impl.main", "project.impl.test");

    importing.assertModuleModuleDepScope("project.impl.main", "project.api.mySourceSet", DependencyScope.COMPILE);
  }

  @Test
  public void testProjectDependencyOnCustomArtifacts2() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("api", "impl"));
    String archiveBaseName = (importing.isGradleOlderThan("7.0") ? "baseName" : "archiveBaseName") + " = 'my-archive'\n";

    importing.importProject(
      importing.createBuildScriptBuilder()
        .allprojects(TestGradleBuildScriptBuilder::withJavaPlugin)
        .project(":api", it -> {
          it
            .addPostfix("""
                          configurations { myConfig }
                          sourceSets { mySourceSet }
                          tasks.create("myJar", Jar) {
                            dependsOn compileMySourceSetJava
                          """ + archiveBaseName + """
                          from project.layout.getBuildDirectory().dir('classes/java/mySourceSet')
                            from new File(project.buildDir, "resources/mySourceSet")
                          }
                          artifacts { myConfig myJar }
                          """);
        })
        .project(":impl", it -> {
          it.addImplementationDependency(it.project(":api", "myConfig"));
        })
        .generate()
    );

    importing.assertModules("project", "project.main", "project.test",
                  "project.api", "project.api.main", "project.api.test", "project.api.mySourceSet",
                  "project.impl", "project.impl.main", "project.impl.test");

    importing.assertModuleModuleDepScope("project.impl.main", "project.api.mySourceSet", DependencyScope.COMPILE);
  }

  @Test
  @TargetVersions("7.0+")
  public void testProjectJarTaskWithUnresolvableProvider() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createProjectSubFile("settings.gradle", importing.settingsScript(it -> {
      it.setProjectName("project");
    }));
    importing.createProjectSubFile("build.gradle", importing.script(it -> {
      it.withJavaPlugin();
      it.addPostfix("""
                      tasks.create('customJar', Jar) {
                        // unresolvable provider
                        from jar.archiveFile.map { it }
                      }
                      """);
    }));
    importing.importProject();

    importing.assertModules("project", "project.main", "project.test");
  }

  @Test
  public void testProjectDependencyOnArtifactsContainingOnlySourceSetsOutputs() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("api", "impl"));

    importing.importProject(
      importing.createBuildScriptBuilder()
        .allprojects(TestGradleBuildScriptBuilder::withJavaPlugin)
        .project(":api", it -> {
          it
            .addPostfix("""
                          sourceSets { extraSourceSet }
                          jar { from sourceSets.extraSourceSet.output }
                          """);
        })
        .project(":impl", it -> {
          it.addImplementationDependency(it.project(":api"));
        })
        .generate()
    );

    importing.assertModules("project", "project.main", "project.test",
                  "project.api", "project.api.main", "project.api.test", "project.api.extraSourceSet",
                  "project.impl", "project.impl.main", "project.impl.test");

    importing.assertModuleModuleDeps("project.impl.main", "project.api.extraSourceSet", "project.api.main");
    importing.assertModuleLibDeps("project.impl.main");
    importing.assertModuleModuleDeps("project.impl.test", "project.impl.main", "project.api.extraSourceSet", "project.api.main");
  }


  @Test
  public void testProjectDependencyOnShadowedArtifacts() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    String shadowVersion = importing.isGradleAtLeast("8.0") ? "8.1.1" : "5.2.0";
    importing.createSettingsFile(importing.including("moduleA", "moduleB"));
    importing.createProjectSubFile("moduleA/build.gradle", importing.script(it -> {
      it.withPlugin("com.github.johnrengelman.shadow", shadowVersion);
      it.withJavaLibraryPlugin();
      it.withMavenCentral();
      it.addApiDependency("org.apache.commons:commons-lang3:3.12.0");
      it.addPostfix("""
                      sourceSets { extraSourceSet }
                      shadowJar {
                        from sourceSets.extraSourceSet.output
                      }
                      """);
    }));

    importing.createProjectSubFile("moduleB/build.gradle",
                         importing.script(it -> {
                           it.withJavaPlugin();
                           it.addImplementationDependency(it.project(":moduleA", "shadow"));
                         }));

    importing.importProject("");

    importing.assertModules("project",
                  "project.moduleA", "project.moduleA.main", "project.moduleA.test", "project.moduleA.extraSourceSet",
                  "project.moduleB", "project.moduleB.main", "project.moduleB.test");

    importing.assertModuleModuleDeps("project.moduleB.main", "project.moduleA.extraSourceSet", "project.moduleA.main");
    importing.assertModuleLibDeps((actual, expected) -> actual.endsWith(expected), "project.moduleB.main", "moduleA-all.jar");
    importing.assertModuleModuleDeps("project.moduleB.test", "project.moduleB.main", "project.moduleA.extraSourceSet", "project.moduleA.main");
  }


  @Test
  @TargetVersions("8.14+")
  @TargetJavaVersion(value = "17+", reason = "Spring Boot 4 Compatibility")
  @TestFor(issues = "IDEA-339492")
  public void testProjectDependencyOnBootJar4Artifact() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("moduleA", "moduleB"));
    importing.createProjectSubFile("moduleB/build.gradle",
                         importing.script(it -> {
                           it.withJavaPlugin();
                           it.addImplementationDependency(it.project(":moduleA"));
                         }));

    String springBootVersion = "4.0.8";
    importing.importProject(importing.script(it -> {
                           it.withMavenCentral();
                           it.withPlugin("org.springframework.boot", springBootVersion);
                           it.allprojects(all -> {
                             all.withMavenCentral();
                             all.applyPlugin("java");
                             all.applyPlugin("org.springframework.boot");
                             all.addPostfix("""
                                                bootJar {
                                                  enabled = true
                                                  mainClass = 'MyApplication'
                                                }
                                                jar {
                                                  enabled = true
                                                  archiveClassifier.set('')
                                                }
                                              """);
                           });
                         }
    ));

    importing.assertModules("project", "project.main", "project.test",
                  "project.moduleA", "project.moduleA.main", "project.moduleA.test",
                  "project.moduleB", "project.moduleB.main", "project.moduleB.test");

    importing.assertModuleModuleDeps("project.moduleB.main", "project.moduleA.main");
    importing.assertModuleLibDeps("project.moduleB.main");
    importing.assertModuleModuleDeps("project.moduleB.test", "project.moduleB.main", "project.moduleA.main");
  }

  @Test
  @TargetVersions("7.6 <=> 8.13")
  @TargetJavaVersion(value = "17+", reason = "Spring Boot 3 Compatibility")
  @TestFor(issues = "IDEA-339492")
  public void testProjectDependencyOnBootJar3Artifact() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("moduleA", "moduleB"));
    importing.createProjectSubFile("moduleB/build.gradle",
                         importing.script(it -> {
                           it.withJavaPlugin();
                           it.addImplementationDependency(it.project(":moduleA"));
                         }));

    String springBootVersion = "3.2.0";
    importing.importProject(importing.script(it -> {
                           it.withMavenCentral();
                           it.withPlugin("org.springframework.boot", springBootVersion);
                           it.allprojects(all -> {
                             all.withMavenCentral();
                             all.applyPlugin("java");
                             all.applyPlugin("org.springframework.boot");
                             all.addPostfix("""
                                                bootJar {
                                                  enabled = true
                                                  mainClass = 'MyApplication'
                                                }
                                                jar {
                                                  enabled = true
                                                  archiveClassifier.set('')
                                                }
                                              """);
                           });
                         }
    ));

    importing.assertModules("project", "project.main", "project.test",
                  "project.moduleA", "project.moduleA.main", "project.moduleA.test",
                  "project.moduleB", "project.moduleB.main", "project.moduleB.test");

    importing.assertModuleModuleDeps("project.moduleB.main", "project.moduleA.main");
    importing.assertModuleLibDeps("project.moduleB.main");
    importing.assertModuleModuleDeps("project.moduleB.test", "project.moduleB.main", "project.moduleA.main");
  }

  @Test
  @TargetVersions("6.8 <=> 7.5.x")
  @TargetJavaVersion(value = "<22", reason = "Spring Boot 2 Compatibility")
  @TestFor(issues = "IDEA-339492")
  public void testProjectDependencyOnBootJar2Artifact() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("moduleA", "moduleB"));
    importing.createProjectSubFile("moduleB/build.gradle",
                         importing.script(it -> {
                           it.withJavaPlugin();
                           it.addImplementationDependency(it.project(":moduleA"));
                         }));

    String springBootVersion = "2.7.18";
    importing.importProject(importing.script(it -> {
                           it.withMavenCentral();
                           it.withPlugin("org.springframework.boot", springBootVersion);
                           it.allprojects(all -> {
                             all.withMavenCentral();
                             all.applyPlugin("java");
                             all.applyPlugin("org.springframework.boot");
                             all.addPostfix("""
                                                bootJar {
                                                  enabled = true
                                                  mainClass = 'MyApplication'
                                                }
                                                jar {
                                                  enabled = true
                                                  archiveClassifier.set('')
                                                }
                                              """);
                           });
                         }
    ));

    importing.assertModules("project", "project.main", "project.test",
                  "project.moduleA", "project.moduleA.main", "project.moduleA.test",
                  "project.moduleB", "project.moduleB.main", "project.moduleB.test");

    importing.assertModuleModuleDeps("project.moduleB.main", "project.moduleA.main");
    importing.assertModuleLibDeps("project.moduleB.main");
    importing.assertModuleModuleDeps("project.moduleB.test", "project.moduleB.main", "project.moduleA.main");
  }


  @Test
  public void testCompileAndRuntimeConfigurationsTransitiveDependencyMerge() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("project1", "project2", "project-tests"));

    importing.importProject(
      importing.createBuildScriptBuilder()
        .subprojects(it -> {
          it
            .withMavenCentral()
            .withJavaPlugin();
        })
        .project(":project1", it -> {
          it
            .withJavaLibraryPlugin()
            .addApiDependency("org.apache.geronimo.specs:geronimo-jms_1.1_spec:1.0");
        })
        .project(":project2", it -> {
          it.addRuntimeOnlyDependency("org.apache.geronimo.specs:geronimo-jms_1.1_spec:1.1.1");
        })
        .project(":project-tests", it -> {
          it
            .addImplementationDependency(it.project(":project1"))
            .addRuntimeOnlyDependency(it.project(":project2"))
            .addImplementationDependency("junit:junit:4.11");
        })
        .generate()
    );

    importing.assertModules("project",
                  "project.project1", "project.project1.main", "project.project1.test",
                  "project.project2", "project.project2.main", "project.project2.test",
                  "project.project-tests", "project.project-tests.main", "project.project-tests.test");

    importing.assertModuleModuleDepScope("project.project-tests.main", "project.project1.main", DependencyScope.COMPILE);
    importing.assertModuleModuleDepScope("project.project-tests.main", "project.project2.main", DependencyScope.RUNTIME);
    importing.assertModuleLibDepScope("project.project-tests.main", "Gradle: org.apache.geronimo.specs:geronimo-jms_1.1_spec:1.0",
                            DependencyScope.PROVIDED);
    importing.assertModuleLibDepScope("project.project-tests.main", "Gradle: org.apache.geronimo.specs:geronimo-jms_1.1_spec:1.1.1",
                            DependencyScope.RUNTIME);

    importing.createProjectSubDirs("project1", "project2", "project-tests");
    maybeAssertCompileClasspathOrderingWithEnabledClasspathPackaging("project.project-tests.main");

    importing.importProjectUsingSingeModulePerGradleProject();

    importing.assertMergedModuleCompileModuleDepScope("project.project-tests", "project.project1");

    importing.assertModuleModuleDepScope("project.project-tests", "project.project2", DependencyScope.RUNTIME, DependencyScope.TEST);
    importing.assertModuleLibDepScope("project.project-tests", "Gradle: org.apache.geronimo.specs:geronimo-jms_1.1_spec:1.0",
                            ar(DependencyScope.PROVIDED));
    importing.assertModuleLibDepScope("project.project-tests", "Gradle: org.apache.geronimo.specs:geronimo-jms_1.1_spec:1.1.1",
                            ar(DependencyScope.RUNTIME, DependencyScope.TEST));
  }

  @Test
  public void testNonDefaultProjectConfigurationDependency() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("project1", "project2"));

    importing.importProject(
      importing.createBuildScriptBuilder()
        .subprojects(it -> {
          it.withMavenCentral();
        })
        .project(":project1", it -> {
          it.addPrefix("""
                           configurations {
                             myConf {
                               description = 'My Conf'
                               transitive = true
                             }
                           }
                         """)
            .addDependency("myConf", "junit:junit:4.11");
        })
        .project(":project2", it -> {
          it.withJavaPlugin()
            .addImplementationDependency(it.project(":project1", "myConf"));
        })
        .generate()
    );

    importing.assertModules("project", "project.project1", "project.project2", "project.project2.main", "project.project2.test");

    importing.assertModuleModuleDeps("project.project2.main");
    importing.assertModuleLibDepScope("project.project2.main", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.project2.main", "Gradle: junit:junit:4.11", DependencyScope.COMPILE);

    importing.importProjectUsingSingeModulePerGradleProject();
    importing.assertModules("project", "project.project1", "project.project2");
    importing.assertModuleModuleDepScope("project.project2", "project.project1");
    importing.assertMergedModuleCompileLibDepScope("project.project2", "Gradle: org.hamcrest:hamcrest-core:1.3");
    importing.assertMergedModuleCompileLibDepScope("project.project2", "Gradle: junit:junit:4.11");
  }

  @Test
  public void testNonDefaultProjectConfigurationDependencyWithMultipleArtifacts() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("project1", "project2"));

    importing.importProject(
      importing.createBuildScriptBuilder()
        .project(":project1", it -> {
          it
            .withMavenCentral()
            .withJavaPlugin()
            .addPostfix("configurations { tests.extendsFrom testRuntime }")
            .withTask("testJar", "Jar", task -> {
              if (importing.isGradleOlderThan("8.0")) {
                task.code("classifier 'test'");
              }
              else {
                task.code("archiveClassifier = 'test'");
              }
              task.code("from project.sourceSets.test.output");
              return null;
            })
            .addPostfix("artifacts { tests testJar }")
            .addPostfix("assemble.dependsOn(testJar)")
            .addTestImplementationDependency("junit:junit:4.11");
        })
        .project(":project2", it -> {
          it
            .withMavenCentral()
            .withJavaPlugin()
            .addTestImplementationDependency(it.project(":project1", "tests"));
        })
        .generate()
    );

    importing.assertModules("project",
                  "project.project1", "project.project1.main", "project.project1.test",
                  "project.project2", "project.project2.main", "project.project2.test");

    importing.assertModuleModuleDeps("project.project1.main", ArrayUtilRt.EMPTY_STRING_ARRAY);
    importing.assertModuleLibDeps("project.project1.main", ArrayUtilRt.EMPTY_STRING_ARRAY);
    importing.assertModuleLibDepScope("project.project1.test", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.project1.test", "Gradle: junit:junit:4.11", DependencyScope.COMPILE);

    importing.assertModuleModuleDeps("project.project2.main", ArrayUtilRt.EMPTY_STRING_ARRAY);
    importing.assertModuleLibDeps("project.project2.main", ArrayUtilRt.EMPTY_STRING_ARRAY);
    if (importing.isGradleOlderThan("7.0")) {
      importing.assertModuleModuleDeps("project.project2.test", "project.project2.main", "project.project1.main", "project.project1.test");
      importing.assertModuleModuleDepScope("project.project2.test", "project.project1.main", DependencyScope.COMPILE);
    }
    else {
      importing.assertModuleModuleDeps("project.project2.test", "project.project2.main", "project.project1.test");
    }
    importing.assertModuleModuleDepScope("project.project2.test", "project.project2.main", DependencyScope.COMPILE);
    importing.assertModuleModuleDepScope("project.project2.test", "project.project1.test", DependencyScope.COMPILE);
    importing.assertProductionOnTestDependencies("project.project2.test", "project.project1.test");
  }

  @Test
  @TargetVersions("<=6.9.x")
  public void testDependencyOnDefaultConfigurationWithAdditionalArtifact() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("project1", "project2"));
    importing.createProjectSubFile("project1/build.gradle",
                         importing.createBuildScriptBuilder()
                           .withJavaPlugin()
                           .addPostfix(
                             "configurations {",
                             "  aParentCfg",
                             "  compile.extendsFrom aParentCfg",
                             "}",
                             "sourceSets {",
                             "  aParentSrc { java.srcDirs = ['src/aParent/java'] }",
                             "  main { java { compileClasspath += aParentSrc.output } }",
                             "}",
                             "task aParentSrcJar(type:Jar) {",
                             "    appendix 'parent'",
                             "    from sourceSets.aParentSrc.output",
                             "}",
                             "artifacts {",
                             "  aParentCfg aParentSrcJar",
                             "}"
                           )
                           .generate()
    );

    TestGradleBuildScriptBuilder builder = importing.createBuildScriptBuilder();
    importing.createProjectSubFile("project2/build.gradle", builder
      .withJavaPlugin()
      .addImplementationDependency(builder.project(":project1"))
      .generate());

    importing.importProject("");

    importing.assertModules("project",
                  "project.project1", "project.project1.main", "project.project1.test", "project.project1.aParentSrc",
                  "project.project2", "project.project2.main", "project.project2.test");

    importing.assertModuleModuleDeps("project.project2.main", "project.project1.main", "project.project1.aParentSrc");
  }


  @Test
  public void testTestModuleDependencyAsArtifactFromTestSourceSetOutput() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("project1", "project2"));

    importing.importProject(
      importing.createBuildScriptBuilder()
        .project(":project1", it -> {
          it
            .withJavaPlugin()
            .addPrefix("configurations { testArtifacts }")
            .withTask("testJar", "Jar", task -> {
              if (importing.isGradleOlderThan("8.0")) {
                task.code("classifier 'test'");
              }
              else {
                task.code("archiveClassifier = 'test'");
              }
              task.code("from sourceSets.test.output");
              return null;
            })
            .addPostfix("artifacts { testArtifacts testJar }");
        })
        .project(":project2", it -> {
          it
            .withJavaPlugin()
            .addTestImplementationDependency(it.project(":project1", "testArtifacts"));
        })
        .generate()
    );

    importing.assertModules("project",
                  "project.project1", "project.project1.main", "project.project1.test",
                  "project.project2", "project.project2.main", "project.project2.test");

    importing.assertModuleModuleDeps("project.project2.main", ArrayUtilRt.EMPTY_STRING_ARRAY);
    importing.assertModuleModuleDeps("project.project2.test", "project.project2.main", "project.project1.test");
    importing.assertProductionOnTestDependencies("project.project2.test", "project.project1.test");

    importing.importProjectUsingSingeModulePerGradleProject();
    importing.assertModules("project", "project.project1", "project.project2");
    importing.assertModuleModuleDeps("project.project2", "project.project1");
  }

  @Test
  public void testTestModuleDependencyAsArtifactFromTestSourceSetOutput2() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("project1", "project2"));

    importing.importProject(
      importing.createBuildScriptBuilder()
        .project(":project1", it -> {
          it
            .withJavaPlugin()
            .addPrefix("configurations { testArtifacts }")
            .withTask("testJar", "Jar", task -> {
              if (importing.isGradleOlderThan("8.0")) {
                task.code("classifier 'test'");
              }
              else {
                task.code("archiveClassifier = 'test'");
              }
              task.code("from sourceSets.test.output");
              return null;
            })
            .addPostfix("artifacts { testArtifacts testJar }");
        })
        .project(":project2", it -> {
          it
            .withJavaPlugin()
            .addImplementationDependency(it.code("project(path: ':project1')"))
            .addTestImplementationDependency(it.project(":project1", "testArtifacts"));
        })
        .generate()
    );

    importing.assertModules("project",
                  "project.project1", "project.project1.main", "project.project1.test",
                  "project.project2", "project.project2.main", "project.project2.test");

    importing.assertModuleModuleDeps("project.project2.main", "project.project1.main");
    importing.assertProductionOnTestDependencies("project.project2.main", ArrayUtilRt.EMPTY_STRING_ARRAY);
    importing.assertModuleModuleDeps("project.project2.test", "project.project2.main", "project.project1.main", "project.project1.test");
    importing.assertProductionOnTestDependencies("project.project2.test", "project.project1.test");

    importing.importProjectUsingSingeModulePerGradleProject();
    importing.assertModules("project", "project.project1", "project.project2");
  }

  @Test
  public void testTestModuleDependencyAsArtifactFromTestSourceSetOutput3() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("project1", "project2"));

    importing.importProject(
      importing.createBuildScriptBuilder()
        .allprojects(p -> {
          p
            .withIdeaPlugin()
            .addPrefix("idea {",
                       "  module {",
                       "    inheritOutputDirs = false",
                       "    outputDir = file(\"buildIdea/main\")",
                       "    testOutputDir = file(\"buildIdea/test\")",
                       "    excludeDirs += file('buildIdea')",
                       "  }",
                       "}");
        })
        .project(":project1", it -> {
          it
            .withJavaPlugin()
            .addPrefix("configurations { testArtifacts }")
            .withTask("testJar", "Jar", task -> {
              if (importing.isGradleOlderThan("8.0")) {
                task.code("classifier 'test'");
              }
              else {
                task.code("archiveClassifier = 'test'");
              }
              task.code("from sourceSets.test.output");
              return null;
            })
            .addPostfix("artifacts { testArtifacts testJar }");
        })
        .project(":project2", it -> {
          it
            .withJavaPlugin()
            .addTestImplementationDependency(it.project(":project1", "testArtifacts"));
        })
        .generate()
    );

    importing.assertModules("project",
                  "project.project1", "project.project1.main", "project.project1.test",
                  "project.project2", "project.project2.main", "project.project2.test");

    importing.assertModuleOutput("project.project1.main", importing.getProjectPath() + "/project1/build/classes/java/main", "");
    importing.assertModuleOutput("project.project1.test", "", importing.getProjectPath() + "/project1/build/classes/java/test");

    importing.assertModuleOutput("project.project2.main", importing.getProjectPath() + "/project2/build/classes/java/main", "");
    importing.assertModuleOutput("project.project2.test", "", importing.getProjectPath() + "/project2/build/classes/java/test");

    importing.assertModuleModuleDeps("project.project2.main", ArrayUtilRt.EMPTY_STRING_ARRAY);
    importing.assertModuleModuleDeps("project.project2.test", "project.project2.main", "project.project1.test");
    importing.assertProductionOnTestDependencies("project.project2.test", "project.project1.test");

    importing.importProjectUsingSingeModulePerGradleProject();
    importing.assertModules("project", "project.project1", "project.project2");
    importing.assertModuleModuleDeps("project.project2", "project.project1");
  }

  @Test
  public void testProjectSubstitutions() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("core", "service", "util"));

    importing.importProject(
      importing.createBuildScriptBuilder()
        .subprojects(p -> {
          p.withMavenCentral();
          p.withJavaPlugin();
          if (importing.isGradleOlderThan("8.0")) {
            p.addPrefix("configurations.all {",
                        "  resolutionStrategy.dependencySubstitution {",
                        "    substitute module('mygroup:core') with project(':core')",
                        "    substitute project(':util') with module('junit:junit:4.11')",
                        "  }",
                        "}");
          }
          else {
            p.addPrefix("configurations.all {",
                        "  resolutionStrategy.dependencySubstitution {",
                        "    substitute module('mygroup:core') using project(':core')",
                        "    substitute project(':util') using module('junit:junit:4.11')",
                        "  }",
                        "}");
          }
        })
        .project(":core", p -> {
          p
            .withJavaLibraryPlugin()
            .addApiDependency(p.project(":util"));
        })
        .project(":service", p -> {
          p.addImplementationDependency("mygroup:core:latest.release");
        })
        .generate()
    );

    importing.assertModules("project",
                  "project.core", "project.core.main", "project.core.test",
                  "project.service", "project.service.main", "project.service.test",
                  "project.util", "project.util.main", "project.util.test");

    importing.assertModuleModuleDeps("project.service.main", "project.core.main");
    importing.assertModuleModuleDepScope("project.service.main", "project.core.main", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.service.main", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.service.main", "Gradle: junit:junit:4.11", DependencyScope.COMPILE);

    importing.importProjectUsingSingeModulePerGradleProject();
    importing.assertModules("project", "project.core", "project.service", "project.util");

    importing.assertMergedModuleCompileModuleDepScope("project.service", "project.core");
    importing.assertMergedModuleCompileLibDepScope("project.service", "Gradle: org.hamcrest:hamcrest-core:1.3");
    importing.assertMergedModuleCompileLibDepScope("project.service", "Gradle: junit:junit:4.11");
  }

  @Test
  public void testProjectSubstitutionsWithTransitiveDeps() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("modA", "modB", "app"));
    importing.importProject(
      importing.createBuildScriptBuilder()
        .subprojects(it -> {
          it
            .withMavenCentral()
            .withJavaLibraryPlugin()
            .addVersion("1.0.0");
        })
        .project(":app", it -> {
          it.addRuntimeOnlyDependency("org.hamcrest:hamcrest-core:1.3")
            .addTestImplementationDependency("project:modA:1.0.0");
          if (importing.isGradleOlderThan("8.0")) {
            it.addPostfix("configurations.all {",
                          "  resolutionStrategy.dependencySubstitution {",
                          "    substitute module('project:modA:1.0.0') with project(':modA')",
                          "    substitute module('project:modB:1.0.0') with project(':modB')",
                          "  }",
                          "}");
          }
          else {
            it.addPostfix("configurations.all {",
                          "  resolutionStrategy.dependencySubstitution {",
                          "    substitute module('project:modA:1.0.0') using project(':modA')",
                          "    substitute module('project:modB:1.0.0') using project(':modB')",
                          "  }",
                          "}");
          }
        })
        .project(":modA", it -> {
          it.addApiDependency(it.project(":modB"));
        })
        .project(":modB", it -> {
          it.addApiDependency("org.hamcrest:hamcrest-core:1.3");
        })
        .generate()
    );

    importing.assertModules("project", "project.app", "project.app.main", "project.app.test",
                  "project.modA", "project.modA.main", "project.modA.test",
                  "project.modB", "project.modB.main", "project.modB.test");

    importing.assertModuleLibDepScope("project.app.main", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.RUNTIME);
    importing.assertModuleModuleDeps("project.app.main");
    importing.assertModuleLibDepScope("project.app.test", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);
    importing.assertModuleModuleDeps("project.app.test", "project.app.main", "project.modA.main", "project.modB.main");

    importing.assertModuleLibDepScope("project.modA.main", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);
    importing.assertModuleModuleDeps("project.modA.main", "project.modB.main");
    importing.assertModuleLibDepScope("project.modA.test", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);
    importing.assertModuleModuleDeps("project.modA.test", "project.modA.main", "project.modB.main");

    importing.assertModuleLibDepScope("project.modB.main", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);
    importing.assertModuleModuleDeps("project.modB.main");
    importing.assertModuleLibDepScope("project.modB.test", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);
    importing.assertModuleModuleDeps("project.modB.test", "project.modB.main");

    importing.importProjectUsingSingeModulePerGradleProject();
    importing.assertModules("project", "project.app", "project.modA", "project.modB");

    importing.assertModuleModuleDeps("project.app", "project.modA", "project.modB");
    importing.assertModuleModuleDepScope("project.app", "project.modA", DependencyScope.TEST);
    importing.assertModuleModuleDepScope("project.app", "project.modB", DependencyScope.TEST);
    importing.assertModuleLibDepScope("project.app", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.RUNTIME, DependencyScope.TEST);

    importing.assertMergedModuleCompileModuleDepScope("project.modA", "project.modB");
    importing.assertMergedModuleCompileLibDepScope("project.modA", "Gradle: org.hamcrest:hamcrest-core:1.3");

    importing.assertModuleModuleDeps("project.modB");
    importing.assertMergedModuleCompileLibDepScope("project.modB", "Gradle: org.hamcrest:hamcrest-core:1.3");
  }

  @Test
  public void testCompileOnlyScope() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .withMavenCentral()
        .addDependency("compileOnly", "junit:junit:4.11")
        .generate()
    );

    importing.assertModules("project", "project.main", "project.test");
    importing.assertModuleModuleDepScope("project.test", "project.main", DependencyScope.COMPILE);

    importing.assertModuleLibDepScope("project.main", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.PROVIDED);
    importing.assertModuleLibDepScope("project.main", "Gradle: junit:junit:4.11", DependencyScope.PROVIDED);

    importing.assertModuleLibDeps("project.test");

    importing.importProjectUsingSingeModulePerGradleProject();
    importing.assertModules("project");

    importing.assertModuleLibDepScope("project", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.PROVIDED);
    importing.assertModuleLibDepScope("project", "Gradle: junit:junit:4.11", DependencyScope.PROVIDED);
  }

  @Test
  public void testCompileOnlyAndRuntimeScope() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .addRuntimeOnlyDependency("org.hamcrest:hamcrest-core:1.3")
        .addCompileOnlyDependency("org.hamcrest:hamcrest-core:1.3")
        .generate()
    );

    importing.assertModules("project", "project.main", "project.test");
    importing.assertModuleModuleDepScope("project.test", "project.main", DependencyScope.COMPILE);

    importing.assertModuleLibDepScope("project.main", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.test", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.RUNTIME);

    importing.importProjectUsingSingeModulePerGradleProject();
    importing.assertModules("project");
    importing.assertModuleLibDepScope("project", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);
  }

  @Test
  public void testCompileOnlyAndCompileScope() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("app"));
    TestGradleBuildScriptBuilder builder = importing.createBuildScriptBuilder();
    importing.importProject(
      builder
        .withMavenCentral()
        .withJavaPlugin()
        .addCompileOnlyDependency(builder.project(":app"))
        .addImplementationDependency("junit:junit:4.11")
        .project(":app", it -> {
          it
            .withJavaPlugin()
            .addImplementationDependency("junit:junit:4.11");
        })
        .generate()
    );

    importing.assertModules("project", "project.main", "project.test",
                  "project.app", "project.app.main", "project.app.test");

    importing.assertModuleModuleDepScope("project.main", "project.app.main", DependencyScope.PROVIDED);
    importing.assertModuleLibDepScope("project.main", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.main", "Gradle: junit:junit:4.11", DependencyScope.COMPILE);

    importing.assertModuleModuleDeps("project.test", "project.main");
    importing.assertModuleModuleDepScope("project.test", "project.main", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.test", "Gradle: junit:junit:4.11", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.test", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);
  }

  @Test
  public void testJavaLibraryPluginConfigurations() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("project1", "project2"));

    importing.importProject(
      importing.createBuildScriptBuilder()
        .subprojects(it -> {
          it.withMavenCentral();
        })
        .project(":project1", p -> {
          p
            .withJavaPlugin()
            .addImplementationDependency(p.project(":project2"));
        })
        .project(":project2", p -> {
          p
            .withJavaLibraryPlugin()
            .addImplementationDependency("junit:junit:4.11")
            .addApiDependency("org.hamcrest:hamcrest-core:1.3");
        })
        .generate()
    );

    importing.assertModules("project",
                  "project.project1", "project.project1.main", "project.project1.test",
                  "project.project2", "project.project2.main", "project.project2.test");

    importing.assertModuleModuleDepScope("project.project1.main", "project.project2.main", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.project1.main", "Gradle: junit:junit:4.11", DependencyScope.RUNTIME);
    importing.assertModuleLibDepScope("project.project1.main", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);

    importing.assertModuleModuleDepScope("project.project1.test", "project.project1.main", DependencyScope.COMPILE);
    importing.assertModuleModuleDepScope("project.project1.test", "project.project2.main", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.project1.test", "Gradle: junit:junit:4.11", DependencyScope.RUNTIME);
    importing.assertModuleLibDepScope("project.project1.test", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);

    importing.assertModuleLibDepScope("project.project2.main", "Gradle: junit:junit:4.11", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.project2.main", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);
    importing.assertModuleModuleDepScope("project.project2.test", "project.project2.main", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.project2.test", "Gradle: junit:junit:4.11", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.project2.test", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);
  }


  @Test
  @TargetVersions("<=6.9.x")
  public void testNonTransitiveConfiguration() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .withMavenCentral()
        .addPrefix("configurations { compile.transitive = false }")
        .addImplementationDependency("junit:junit:4.11")
        .generate()
    );

    importing.assertModules("project", "project.main", "project.test");
    importing.assertModuleModuleDepScope("project.test", "project.main", DependencyScope.COMPILE);

    importing.assertModuleLibDepScope("project.main", "Gradle: junit:junit:4.11", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.main", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);

    importing.assertModuleLibDepScope("project.test", "Gradle: junit:junit:4.11", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.test", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);

    importing.importProjectUsingSingeModulePerGradleProject();
    importing.assertModules("project");

    importing.assertMergedModuleCompileLibDepScope("project", "Gradle: junit:junit:4.11");

    importing.assertModuleLibDepScope("project", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);
  }

  @Test
  public void testProvidedTransitiveDependencies() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("projectA", "projectB", "projectC"));
    importing.importProject(
      importing.createBuildScriptBuilder()
        .project(":projectA", it -> {
          it.withJavaPlugin();
        })
        .project(":projectB", it -> {
          it
            .withJavaLibraryPlugin()
            .addApiDependency(it.project(":projectA"));
        })
        .project(":projectC", it -> {
          it
            .applyPlugin("war")
            .addDependency("providedCompile", it.project(":projectB"));
        })
        .generate()
    );

    importing.assertModules("project",
                  "project.projectA", "project.projectA.main", "project.projectA.test",
                  "project.projectB", "project.projectB.main", "project.projectB.test",
                  "project.projectC", "project.projectC.main", "project.projectC.test");

    importing.assertModuleModuleDepScope("project.projectB.main", "project.projectA.main", DependencyScope.COMPILE);
    importing.assertModuleModuleDepScope("project.projectC.main", "project.projectA.main", DependencyScope.PROVIDED);
    importing.assertModuleModuleDepScope("project.projectC.main", "project.projectB.main", DependencyScope.PROVIDED);

    importing.createProjectSubDirs("projectA", "projectB", "projectC");
    maybeAssertCompileClasspathOrderingWithEnabledClasspathPackaging("project.projectC.main");

    importing.importProjectUsingSingeModulePerGradleProject();
    importing.assertModules("project", "project.projectA", "project.projectB", "project.projectC");
    importing.assertMergedModuleCompileModuleDepScope("project.projectB", "project.projectA");
    importing.assertModuleModuleDepScope("project.projectC", "project.projectA", DependencyScope.PROVIDED);
    importing.assertModuleModuleDepScope("project.projectC", "project.projectB", DependencyScope.PROVIDED);
  }

  @Test
  public void testProjectConfigurationDependencyWithDependencyOnTestOutput() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("project1", "project2"));

    importing.importProject(
      importing.createBuildScriptBuilder()
        .subprojects(it -> {
          it.withMavenCentral();
        })
        .project(":project1", it -> {
          it.withJavaPlugin()
            .addPrefix("configurations {",
                       "  testOutput",
                       "  testOutput.extendsFrom (testImplementation)",
                       "}")
            .addDependency("testOutput", it.code("sourceSets.test.output"))
            .addTestImplementationDependency("junit:junit:4.11");
        })
        .project(":project2", it -> {
          it.withJavaPlugin()
            .addImplementationDependency(it.code("project(path: ':project1')"))
            .addTestImplementationDependency("junit:junit:4.11")
            .addTestImplementationDependency(it.project(":project1", "testOutput"));
        })
        .generate()
    );

    importing.assertModules("project",
                  "project.project1", "project.project1.main", "project.project1.test",
                  "project.project2", "project.project2.main", "project.project2.test");

    importing.assertModuleModuleDepScope("project.project1.test", "project.project1.main", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.project1.test", "Gradle: junit:junit:4.11", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.project1.test", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);

    importing.assertModuleModuleDepScope("project.project2.main", "project.project1.main", DependencyScope.COMPILE);

    importing.assertModuleModuleDepScope("project.project2.test", "project.project2.main", DependencyScope.COMPILE);
    importing.assertModuleModuleDepScope("project.project2.test", "project.project1.test", DependencyScope.COMPILE);
    importing.assertModuleModuleDepScope("project.project2.test", "project.project1.main", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.project2.test", "Gradle: junit:junit:4.11", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.project2.test", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);
  }

  @Test
  public void testJavadocAndSourcesForDependencyWithMultipleArtifacts() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleSystemSettings.getInstance().setDownloadSources(true);
    importing.createProjectSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/ivy-1.0-SNAPSHOT.xml",
                         """
                           <?xml version="1.0" encoding="UTF-8"?>
                           <ivy-module version="2.0" xmlns:m="http://ant.apache.org/ivy/maven">
                             <info organisation="depGroup" module="depArtifact" revision="1.0-SNAPSHOT" status="integration" publication="20170817121528"/>
                             <configurations>
                               <conf name="compile" visibility="public"/>
                               <conf name="default" visibility="public" extends="compile"/>
                               <conf name="sources" visibility="public"/>
                               <conf name="javadoc" visibility="public"/>
                             </configurations>
                             <publications>
                               <artifact name="depArtifact" type="jar" ext="jar" conf="compile"/>
                               <artifact name="depArtifact" type="source" ext="jar" conf="sources" m:classifier="sources"/>
                               <artifact name="depArtifact" type="javadoc" ext="jar" conf="javadoc" m:classifier="javadoc"/>
                               <artifact name="depArtifact-api" type="javadoc" ext="jar" conf="javadoc" m:classifier="javadoc"/>
                               <artifact name="depArtifact-api" type="source" ext="jar" conf="sources" m:classifier="sources"/>
                             </publications>
                             <dependencies/>
                           </ivy-module>
                           """);
    VirtualFile classesJar = importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/depArtifact-1.0-SNAPSHOT.jar");
    VirtualFile javadocJar = importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/depArtifact-1.0-SNAPSHOT-javadoc.jar");
    VirtualFile sourcesJar = importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/depArtifact-1.0-SNAPSHOT-sources.jar");
    importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/depArtifact-api-1.0-SNAPSHOT.jar");
    importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/depArtifact-api-1.0-SNAPSHOT-javadoc.jar");
    importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/depArtifact-api-1.0-SNAPSHOT-sources.jar");

    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .addPrefix("repositories { ivy { url = file('repo') } }")
        .addImplementationDependency("depGroup:depArtifact:1.0-SNAPSHOT")
        .withIdeaPlugin()
        .addPrefix("idea.module.downloadJavadoc = true")
        .generate()
    );

    importing.assertModules("project", "project.main", "project.test");

    importing.assertModuleModuleDepScope("project.test", "project.main", DependencyScope.COMPILE);

    final String depName = "Gradle: depGroup:depArtifact:1.0-SNAPSHOT";
    importing.assertModuleLibDep("project.main", depName, classesJar.getUrl(), sourcesJar.getUrl(), javadocJar.getUrl());
    importing.assertModuleLibDepScope("project.main", depName, DependencyScope.COMPILE);
    importing.assertModuleLibDep("project.test", depName, classesJar.getUrl(), sourcesJar.getUrl(), javadocJar.getUrl());
    importing.assertModuleLibDepScope("project.test", depName, DependencyScope.COMPILE);

    importing.importProjectUsingSingeModulePerGradleProject();
    importing.assertModules("project");

    importing.assertModuleLibDep("project", depName, classesJar.getUrl(), sourcesJar.getUrl(), javadocJar.getUrl());
    importing.assertMergedModuleCompileLibDepScope("project", depName);
  }

  @Test
  public void testJavadocAndSourcesForDependencyWithMultipleArtifactsWithIvyLayout() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleSystemSettings.getInstance().setDownloadSources(true);
    // IvyArtifactRepository.IVY_ARTIFACT_PATTERN = "[organisation]/[module]/[revision]/[type]s/[artifact](.[ext])"
    importing.createProjectSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/ivys/ivy.xml",
                         """
                           <?xml version="1.0" encoding="ISO-8859-1"?>
                           <ivy-module version="1.0">
                             <info organisation="depGroup" module="depArtifact" revision="1.0-SNAPSHOT" status="integration"/>
                             <configurations>
                               <conf name="lib-core"/>
                               <conf name="lib" extends="lib-core"/>
                               <conf name="default" extends="lib"/>
                               <conf name="sources"/>
                               <conf name="javadoc"/>
                             </configurations>
                             <publications>
                               <artifact name="depArtifact-lib-core" ext="jar" type="jar" conf="lib-core"/>
                               <artifact name="depArtifact-lib-core" ext="src.jar" type="source" conf="sources"/>
                               <artifact name="depArtifact-lib-core" ext="doc.jar" type="javadoc" conf="javadoc"/>
                               <artifact name="depArtifact" ext="jar" type="jar" conf="default"/>
                               <artifact name="depArtifact" ext="src.jar" type="source" conf="sources"/>
                               <artifact name="depArtifact" ext="doc.jar" type="javadoc" conf="javadoc"/>
                               <artifact name="depArtifact-lib" ext="jar" type="jar" conf="lib"/>
                               <artifact name="depArtifact-lib" ext="src.jar" type="source" conf="sources"/>
                               <artifact name="depArtifact-lib" ext="doc.jar" type="javadoc" conf="javadoc"/>
                             </publications>
                             <dependencies/>
                           </ivy-module>
                           """);
    List<String> classesPaths = List.of(
      importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/jars/depArtifact.jar").getUrl(),
      importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/jars/depArtifact-lib.jar").getUrl(),
      importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/jars/depArtifact-lib-core.jar").getUrl());
    List<String> sourcesPaths = List.of(
      importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/sources/depArtifact.src.jar").getUrl(),
      importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/sources/depArtifact-lib.src.jar").getUrl(),
      importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/sources/depArtifact-lib-core.src.jar").getUrl());
    List<String> javadocPaths = List.of(
      importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/javadocs/depArtifact.doc.jar").getUrl(),
      importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/javadocs/depArtifact-lib.doc.jar").getUrl(),
      importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/javadocs/depArtifact-lib-core.doc.jar").getUrl());

    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .addPrefix("repositories { ivy { url = file('repo') \n layout('ivy') } }")
        .addImplementationDependency("depGroup:depArtifact:1.0-SNAPSHOT")
        .withIdeaPlugin()
        .addPrefix("idea.module.downloadJavadoc = true")
        .generate()
    );

    importing.assertModules("project", "project.main", "project.test");

    importing.assertModuleModuleDepScope("project.test", "project.main", DependencyScope.COMPILE);

    final String depName = "Gradle: depGroup:depArtifact:1.0-SNAPSHOT";
    importing.assertModuleLibDep("project.main", depName, classesPaths, sourcesPaths, javadocPaths);
    importing.assertModuleLibDepScope("project.main", depName, DependencyScope.COMPILE);
    importing.assertModuleLibDep("project.test", depName, classesPaths, sourcesPaths, javadocPaths);
    importing.assertModuleLibDepScope("project.test", depName, DependencyScope.COMPILE);
  }

  @Test
  public void testJavadocAndSourcesForDependencyWithMultipleArtifactsWithCustomIvyLayout() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleSystemSettings.getInstance().setDownloadSources(true);
    final String customIvyPattern = "[organisation]/[module]/[revision]/[module]_[artifact]_[revision]_[type].[ext]";
    importing.createProjectSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/depArtifact_ivy_1.0-SNAPSHOT_ivy.xml",
                         """
                           <?xml version="1.0" encoding="ISO-8859-1"?>
                           <ivy-module version="1.0">
                             <info organisation="depGroup" module="depArtifact" revision="1.0-SNAPSHOT" status="integration"/>
                             <configurations>
                               <conf name="default"/>
                               <conf name="sources"/>
                               <conf name="javadoc"/>
                             </configurations>
                             <publications>
                               <artifact name="custom_lib" ext="jar" type="exec" conf="default"/>
                               <artifact name="custom_lib" ext="jar" type="srcs" conf="sources"/>
                               <artifact name="custom_lib" ext="jar" type="docs" conf="javadoc"/>
                               <artifact name="custom_lib_core" ext="jar" type="exec" conf="default"/>
                               <artifact name="custom_lib_core" ext="jar" type="srcs" conf="sources"/>
                               <artifact name="custom_lib_core" ext="jar" type="docs" conf="javadoc"/>
                               <artifact name="custom" ext="jar" type="exec" conf="default"/>
                               <artifact name="custom" ext="jar" type="srcs" conf="sources"/>
                               <artifact name="custom" ext="jar" type="docs" conf="javadoc"/>
                             </publications>
                             <dependencies/>
                           </ivy-module>
                           """);
    List<String> classesPaths = List.of(
      importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/depArtifact_custom_1.0-SNAPSHOT_exec.jar").getUrl(),
      importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/depArtifact_custom_lib_1.0-SNAPSHOT_exec.jar").getUrl(),
      importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/depArtifact_custom_lib_core_1.0-SNAPSHOT_exec.jar").getUrl());
    List<String> sourcesPaths = List.of(
      importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/depArtifact_custom_1.0-SNAPSHOT_srcs.jar").getUrl(),
      importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/depArtifact_custom_lib_1.0-SNAPSHOT_srcs.jar").getUrl(),
      importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/depArtifact_custom_lib_core_1.0-SNAPSHOT_srcs.jar").getUrl());
    List<String> javadocPaths = List.of(
      importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/depArtifact_custom_1.0-SNAPSHOT_docs.jar").getUrl(),
      importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/depArtifact_custom_lib_1.0-SNAPSHOT_docs.jar").getUrl(),
      importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/depArtifact_custom_lib_core_1.0-SNAPSHOT_docs.jar").getUrl());

    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .addPrefix("repositories { ivy { artifactPattern('repo/" + customIvyPattern + "') } }")
        .addImplementationDependency("depGroup:depArtifact:1.0-SNAPSHOT")
        .withIdeaPlugin()
        .addPrefix("idea.module.downloadJavadoc = true")
        .generate()
    );

    importing.assertModules("project", "project.main", "project.test");

    importing.assertModuleModuleDepScope("project.test", "project.main", DependencyScope.COMPILE);

    final String depName = "Gradle: depGroup:depArtifact:1.0-SNAPSHOT";
    importing.assertModuleLibDep("project.main", depName, classesPaths, sourcesPaths, javadocPaths);
    importing.assertModuleLibDepScope("project.main", depName, DependencyScope.COMPILE);
    importing.assertModuleLibDep("project.test", depName, classesPaths, sourcesPaths, javadocPaths);
    importing.assertModuleLibDepScope("project.test", depName, DependencyScope.COMPILE);
  }

  @Test
  public void testScopeConflictOnDependencyWithMultipleConfigurations() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createProjectSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/ivy-1.0-SNAPSHOT.xml",
                         """
                           <?xml version="1.0" encoding="ISO-8859-1"?>
                           <ivy-module version="1.0">
                             <info organisation="depGroup" module="depArtifact" revision="1.0-SNAPSHOT" status="integration"/>
                             <configurations>
                               <conf name="api"/>
                               <conf name="runtime" extends="api"/>
                             </configurations>
                             <publications>
                               <artifact name="depArtifact-api" ext="jar" type="jar" conf="api"/>
                               <artifact name="depArtifact-runtime" ext="jar" type="jar" conf="runtime"/>
                             </publications>
                             <dependencies/>
                           </ivy-module>
                           """);
    String apiJar = importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/depArtifact-api-1.0-SNAPSHOT.jar").getUrl();
    String runtimeJar = importing.createProjectJarSubFile("repo/depGroup/depArtifact/1.0-SNAPSHOT/depArtifact-runtime-1.0-SNAPSHOT.jar").getUrl();

    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .addPrefix("repositories { ivy { url = file('repo') } }")
        .addPrefix("""
                     dependencies {
                       implementation('depGroup:depArtifact:1.0-SNAPSHOT') { targetConfiguration = 'api' }
                       runtimeOnly('depGroup:depArtifact:1.0-SNAPSHOT') { targetConfiguration = 'runtime' }
                     }
                     """)
        .withIdeaPlugin()
        .generate()
    );

    importing.assertModules("project", "project.main", "project.test");

    importing.assertModuleModuleDepScope("project.test", "project.main", DependencyScope.COMPILE);

    // Gradle itself can correctly resolve the above dependencies as follows:
    // - compileClasspath: listOf(apiJar)
    // - runtimeClasspath: listOf(apiJar, runtimeJar)
    // Unfortunately, since the dependencies' GAV coordinates are the same, IntelliJ merges the 2 JAR artifacts into a single dependency.
    // For lack of a better option, such a dependency should have a scope that covers all the scopes of its artifacts (e.g. if apiJar is in
    // COMPILE scope and runtimeJar is in RUNTIME, then the merged dependency should inherit the broader COMPILE scope). This allows the IDE
    // to provide assistance to the developer when they're writing code that uses the dependency.
    // For context, see IDEA-338741
    final String depName = "Gradle: depGroup:depArtifact:1.0-SNAPSHOT";
    importing.assertModuleLibDep("project.main", depName, List.of(apiJar, runtimeJar), null, null);
    importing.assertModuleLibDepScope("project.main", depName, DependencyScope.COMPILE);
    importing.assertModuleLibDep("project.test", depName, List.of(apiJar, runtimeJar), null, null);
    importing.assertModuleLibDepScope("project.test", depName, DependencyScope.COMPILE);
  }

  @Test
  public void testAnnotationProcessorDependencies() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    var lombok = "org.projectlombok:lombok:1.16.2";
    importing.importProject(importing.script(it -> {
      it.withJavaPlugin();
      it.withMavenCentral();
      it.addDependency("compileOnly", lombok);
      it.addDependency("testCompileOnly", lombok);
      it.addDependency("annotationProcessor", lombok);
    }));
    importing.assertModuleLibDepScope("project.main", "Gradle: " + lombok, DependencyScope.PROVIDED);
  }

  @Test // https://youtrack.jetbrains.com/issue/IDEA-223152
  public void testTransformedProjectDependency() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("lib-1", "lib-2"));
    importing.createProjectSubDirs("lib-1", "lib-2");

    importing.importProject(
      """
        import java.nio.file.Files
        import java.util.zip.ZipEntry
        import java.util.zip.ZipException
        import java.util.zip.ZipFile
        import org.gradle.api.artifacts.transform.TransformParameters
        
        abstract class Unzip implements TransformAction<TransformParameters.None> {
            @InputArtifact
            abstract Provider<FileSystemLocation> getInputArtifact()
        
            @Override
            void transform(TransformOutputs outputs) {
                def input = inputArtifact.get().asFile
                def unzipDir = outputs.dir(input.name)
                unzipTo(input, unzipDir)
            }
        
            private static void unzipTo(File zipFile, File unzipDir) {
                new ZipFile(zipFile).withCloseable { zip ->
                    def outputDirectoryCanonicalPath = unzipDir.canonicalPath
                    for (entry in zip.entries()) {
                        unzipEntryTo(unzipDir, outputDirectoryCanonicalPath, zip, entry)
                    }
                }
            }
        
            private static unzipEntryTo(File outputDirectory, String outputDirectoryCanonicalPath, ZipFile zip, ZipEntry entry) {
                def output = new File(outputDirectory, entry.name)
                if (!output.canonicalPath.startsWith(outputDirectoryCanonicalPath)) {
                    throw new ZipException("Zip entry '${entry.name}' is outside of the output directory")
                }
                if (entry.isDirectory()) {
                    output.mkdirs()
                } else {
                    output.parentFile.mkdirs()
                    zip.getInputStream(entry).withCloseable { Files.copy(it, output.toPath()) }
                }
            }
        }
        
        allprojects {
            apply plugin: 'java'
        }
        
        def processed = Attribute.of('processed', Boolean)
        def artifactType = Attribute.of('artifactType', String)
        
        
        dependencies {
            attributesSchema {
                attribute(processed)
            }
        
            artifactTypes.getByName("jar") {
                attributes.attribute(processed, false)\s
            }
        
            registerTransform(Unzip) {
                from.attribute(artifactType, 'jar').attribute(processed, false)
                to.attribute(artifactType, 'java-classes-directory').attribute(processed, true)
            }
        
            implementation project(':lib-1')
            implementation project(':lib-2')
        }
        
        
        configurations.all {
            afterEvaluate {
                if (canBeResolved) {
                    attributes.attribute(processed, true)
                }
            }
        }"""
    );

    importing.assertModules("project", "project.main", "project.test",
                  "project.lib-1", "project.lib-1.main", "project.lib-1.test",
                  "project.lib-2", "project.lib-2.main", "project.lib-2.test");

    importing.assertModuleModuleDepScope("project.test", "project.main", DependencyScope.COMPILE);
    importing.assertModuleModuleDepScope("project.lib-1.test", "project.lib-1.main", DependencyScope.COMPILE);
    importing.assertModuleModuleDepScope("project.lib-2.test", "project.lib-2.main", DependencyScope.COMPILE);

    importing.assertModuleModuleDeps("project.main", "project.lib-1.main", "project.lib-2.main");

    runTask("build");
    importing.importProject();

    importing.assertModules("project", "project.main", "project.test",
                  "project.lib-1", "project.lib-1.main", "project.lib-1.test",
                  "project.lib-2", "project.lib-2.main", "project.lib-2.test");

    importing.assertModuleModuleDepScope("project.test", "project.main", DependencyScope.COMPILE);
    importing.assertModuleModuleDepScope("project.lib-1.test", "project.lib-1.main", DependencyScope.COMPILE);
    importing.assertModuleModuleDepScope("project.lib-2.test", "project.lib-2.main", DependencyScope.COMPILE);

    importing.assertModuleModuleDeps("project.main", ArrayUtil.EMPTY_STRING_ARRAY);


    BiPredicate<? super String, ? super String> predicate = (String actual, String expected) -> {
      return actual.equals(expected);
    };

    importing.assertModuleLibDeps(predicate, "project.main", "Gradle: lib-1.jar", "Gradle: lib-2.jar");
  }

  @Test
  public void testSourcesJavadocAttachmentFromGradleCache() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    var dependency = "junit:junit:4.12";
    var dependencyName = "Gradle: junit:junit:4.12";
    var dependencyJar = "junit-4.12.jar";
    var dependencySourcesJar = "junit-4.12-sources.jar";
    var dependencyJavadocJar = "junit-4.12-javadoc.jar";

    importing.importProject(importing.script(it -> {
      it.withJavaPlugin();
      it.withMavenCentral();
      // download classes and sources - the default import settings
      it.addTestImplementationDependency(dependency);
    }));
    importing.assertModules("project", "project.main", "project.test");

    WriteAction.runAndWait(() -> {
      LibraryOrderEntry regularLibFromGradleCache = assertSingleLibraryOrderEntry("project.test", dependencyName);
      Library library = regularLibFromGradleCache.getLibrary();
      ApplicationManager.getApplication().runWriteAction(() -> library.getTable().removeLibrary(library));
    });

    importing.importProject(importing.script(it -> {
      it.withJavaPlugin();
      it.withIdeaPlugin();
      it.withMavenCentral();
      // download classes and sources - the default import settings
      it.addTestImplementationDependency(dependency);
      it.addPrefix(
        "idea.module {",
        "  downloadJavadoc = true",
        "  downloadSources = false", // should be already available in Gradle cache
        "}");
    }));

    importing.assertModules("project", "project.main", "project.test");

    LibraryOrderEntry regularLibFromGradleCache = assertSingleLibraryOrderEntry("project.test", dependencyName);
    assertThat(regularLibFromGradleCache.getRootFiles(OrderRootType.CLASSES))
      .hasSize(1)
      .allSatisfy(file -> assertEquals(dependencyJar, file.getName()));

    String binaryPath = PathUtil.getLocalPath(regularLibFromGradleCache.getRootFiles(OrderRootType.CLASSES)[0]);
    Ref<Boolean> sourceFound = Ref.create(false);
    Ref<Boolean> docFound = Ref.create(false);
    checkIfSourcesOrJavadocsCanBeAttached(binaryPath, sourceFound, docFound);

    if (sourceFound.get()) {
      assertThat(regularLibFromGradleCache.getRootFiles(OrderRootType.SOURCES))
        .hasSize(1)
        .allSatisfy(file -> assertEquals(dependencySourcesJar, file.getName()));
    }
    if (docFound.get()) {
      assertThat(regularLibFromGradleCache.getRootFiles(JavadocOrderRootType.getInstance()))
        .hasSize(1)
        .allSatisfy(file -> assertEquals(dependencyJavadocJar, file.getName()));
    }
  }

  @Test
  @TargetVersions({"6.1+", GRADLE_ANT_INTEGRATION_DEPRECATED})
  public void testSourcesJavadocAttachmentFromClassesFolder() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createSettingsFile(importing.including("aLib"));
    importing.createProjectSubFile("aLib/build.gradle",
                         """
                           plugins {
                               id 'java-library'
                               id 'maven-publish'
                           }
                           java {
                               withJavadocJar()
                               withSourcesJar()
                           }
                           publishing {
                               publications {
                                   mavenJava(MavenPublication) {
                                       artifactId = 'aLib'
                                       groupId = 'test'
                                       version = '1.0-SNAPSHOT'
                                       from components.java
                                   }
                                   mavenJava1(MavenPublication) {
                                       artifactId = 'aLib'
                                       groupId = 'test'
                                       version = '1.0-SNAPSHOT-1'
                                       from components.java
                                   }
                                   mavenJava2(MavenPublication) {
                                       artifactId = 'aLib'
                                       groupId = 'test'
                                       version = '1.0-SNAPSHOT-2'
                                       from components.java
                                   }
                               }
                           }
                           configurations {
                               libConf
                           }
                           dependencies {
                               libConf 'test:aLib:1.0-SNAPSHOT'
                           }
                           task moveALibToGradleUserHome() {
                               dependsOn publishToMavenLocal
                               doLast {
                                   repositories.add(repositories.mavenLocal())
                                   def libArtifact = configurations.libConf.singleFile
                                   def libRepoFolder = libArtifact.parentFile.parentFile
                                   ant.move file: libRepoFolder,
                                            todir: new File(gradle.gradleUserHomeDir, '/caches/ij_test_repo/test')
                               }
                           }
                           
                           interface FileSystemOperationsInjector {
                               @Inject FileSystemOperations getFileSystemOperations()
                           }
                           
                           task removeALibFromGradleUserHome(type: DefaultTask) {
                               def injector = project.objects.newInstance(FileSystemOperationsInjector)
                               doLast {
                                 def attemptsLeft = 10;
                                 while (attemptsLeft > 0) {
                                   attemptsLeft--;
                                   try {
                                     injector.fileSystemOperations.delete {
                                       delete new File(gradle.gradleUserHomeDir, '/caches/ij_test_repo/test')
                                       followSymlinks = true
                                     }
                                     break;
                                   } catch (Exception e) {
                                     if (attemptsLeft == 0) {
                                       throw e;
                                     } else {
                                        Thread.sleep(1000);
                                     }
                                   }
                                 }
                               }
                           }""");
    importing.importProject(importing.createBuildScriptBuilder()
                    .generate());
    importing.assertModules("project",
                  "project.aLib", "project.aLib.main", "project.aLib.test");

    runTask(":aLib:moveALibToGradleUserHome");
    try {
      importing.importProject(importing.createBuildScriptBuilder()
                      .withJavaPlugin()
                      .withIdeaPlugin()
                      .addRepository(" maven { url = new File(gradle.gradleUserHomeDir, 'caches/ij_test_repo')} ")
                      .addDependency("implementation 'test:aLib:1.0-SNAPSHOT-1'")
                      .addPrefix(
                        "idea.module {",
                        "  downloadJavadoc = true",
                        "  downloadSources = false",
                        "}")
                      .generate());
    }
    finally {
      runTask(":aLib:removeALibFromGradleUserHome");
    }

    importing.assertModules("project", "project.main", "project.test",
                  "project.aLib", "project.aLib.main", "project.aLib.test");

    LibraryOrderEntry aLib = assertSingleLibraryOrderEntry("project.test", "Gradle: test:aLib:1.0-SNAPSHOT-1");
    assertThat(aLib.getRootFiles(OrderRootType.CLASSES))
      .hasSize(1)
      .allSatisfy(file -> assertEquals("aLib-1.0-SNAPSHOT-1.jar", file.getName()));
    assertThat(aLib.getRootFiles(OrderRootType.SOURCES))
      .hasSize(1)
      .allSatisfy(file -> assertEquals("aLib-1.0-SNAPSHOT-1-sources.jar", file.getName()));
    assertThat(aLib.getRootFiles(JavadocOrderRootType.getInstance()))
      .hasSize(1)
      .allSatisfy(file -> assertEquals("aLib-1.0-SNAPSHOT-1-javadoc.jar", file.getName()));
  }

  @Test
  public void testModifiedSourceSetClasspathFileCollectionDependencies() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .withMavenCentral()
        .addImplementationDependency("junit:junit:4.11")
        .addPrefix("""
                     afterEvaluate {
                         def mainSourceSet = sourceSets['main']
                         def mainClassPath = mainSourceSet.compileClasspath
                         def exclusion = mainClassPath.filter { it.name.contains('junit') }
                         mainSourceSet.compileClasspath = mainClassPath - exclusion
                     }""")
        .generate()
    );

    importing.assertModules("project", "project.main", "project.test");

    importing.assertModuleLibDeps("project.main", "Gradle: org.hamcrest:hamcrest-core:1.3", "Gradle: junit:junit:4.11");
    importing.assertModuleLibDepScope("project.main", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.main", "Gradle: junit:junit:4.11", DependencyScope.RUNTIME);

    importing.assertModuleLibDeps("project.test", "Gradle: junit:junit:4.11", "Gradle: org.hamcrest:hamcrest-core:1.3");
    importing.assertModuleLibDepScope("project.test", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.test", "Gradle: junit:junit:4.11", DependencyScope.COMPILE);
  }

  @Test
  public void testModifiedSourceSetClasspathFileCollectionCallableDependenciesFromCallable() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .withMavenCentral()
        .addImplementationDependency("junit:junit:4.11")
        .addPrefix("""
                     afterEvaluate {
                         def mainSourceSet = sourceSets['main']
                         def mainClassPath = mainSourceSet.compileClasspath
                         def exclusion = mainClassPath.filter { it.name.contains('junit') }
                         mainSourceSet.compileClasspath = project.files { mainClassPath - exclusion }
                     }""")
        .generate()
    );

    importing.assertModules("project", "project.main", "project.test");

    importing.assertModuleLibDeps("project.main", "Gradle: org.hamcrest:hamcrest-core:1.3", "Gradle: junit:junit:4.11");
    importing.assertModuleLibDepScope("project.main", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.main", "Gradle: junit:junit:4.11", DependencyScope.RUNTIME);

    importing.assertModuleLibDeps("project.test", "Gradle: junit:junit:4.11", "Gradle: org.hamcrest:hamcrest-core:1.3");
    importing.assertModuleLibDepScope("project.test", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.test", "Gradle: junit:junit:4.11", DependencyScope.COMPILE);
  }

  @Test
  public void testModifiedSourceSetClasspathFileCollectionCallableDependenciesFromProvider() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .withMavenCentral()
        .addImplementationDependency("junit:junit:4.11")
        .addPrefix("""
                     afterEvaluate {
                         def mainSourceSet = sourceSets['main']
                         def mainClassPath = mainSourceSet.compileClasspath
                         def exclusion = mainClassPath.filter { it.name.contains('junit') }
                         mainSourceSet.compileClasspath = project.files(project.provider { mainClassPath - exclusion })
                     }""")
        .generate()
    );

    importing.assertModules("project", "project.main", "project.test");

    importing.assertModuleLibDeps("project.main", "Gradle: org.hamcrest:hamcrest-core:1.3", "Gradle: junit:junit:4.11");
    importing.assertModuleLibDepScope("project.main", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.main", "Gradle: junit:junit:4.11", DependencyScope.RUNTIME);

    importing.assertModuleLibDeps("project.test", "Gradle: junit:junit:4.11", "Gradle: org.hamcrest:hamcrest-core:1.3");
    importing.assertModuleLibDepScope("project.test", "Gradle: org.hamcrest:hamcrest-core:1.3", DependencyScope.COMPILE);
    importing.assertModuleLibDepScope("project.test", "Gradle: junit:junit:4.11", DependencyScope.COMPILE);
  }

  @Test
  public void testCompilationTaskClasspathDependencies() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .withMavenCentral()
        .addPostfix(
          "  configurations {",
          "    custom1",
          "    custom2",
          "  }",
          "  sourceSets {",
          "    customSrc",
          "  }",
          "  dependencies {",
          "    custom1 'junit:junit:4.12'",
          "    custom2 'org.hamcrest:hamcrest-core:1.3'",
          "  }",
          "  compileJava { classpath += configurations.custom1 }",
          "  compileCustomSrcJava { classpath += configurations.custom2 }"
        )
        .generate()
    );

    importing.assertModules("project", "project.main", "project.test", "project.customSrc");
    importing.assertModuleLibDeps("project.test");
    importing.assertModuleLibDeps("project.main", "Gradle: junit:junit:4.12", "Gradle: org.hamcrest:hamcrest-core:1.3");
    importing.assertModuleLibDeps("project.customSrc", "Gradle: org.hamcrest:hamcrest-core:1.3");
  }

  @Test
  @TargetVersions("7.4+")
  public void testVersionCatalogsModelImport() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    final VirtualFile toml1 = importing.createProjectSubFile("my_versions.toml", "[libraries]\n" +
                                                                       "mylib = \"junit:junit:4.12\"");
    final VirtualFile toml2 = importing.createProjectSubFile("my_versions_2.toml", "[libraries]\n" +
                                                                         "myOtherLib = \"org.hamcrest:hamcrest-core:1.3\"");
    importing.createSettingsFile("""
                         dependencyResolutionManagement {
                             versionCatalogs {
                                 fooLibs {
                                     from(files('my_versions.toml'))
                                 }
                                 barLibs {
                                     from(files('my_versions_2.toml'))
                                 }
                             }
                         }""");
    importing.importProject(importing.createBuildScriptBuilder()
                    .withJavaPlugin()
                    .addPostfix(
                      "dependencies {",
                      "  testImplementation fooLibs.mylib",
                      "  testImplementation barLibs.myOtherLib",
                      "}"
                    ).generate());

    VersionCatalogsLocator locator = importing.getProject().getService(VersionCatalogsLocator.class);
    final Map<String, Path> stringStringMap = locator.getVersionCatalogsForModule(importing.getModule("project.main"));
    assertThat(stringStringMap).containsOnly(entry("fooLibs", Path.of(toml1.getPath())),
                                             entry("barLibs", Path.of(toml2.getPath())));
  }

  @SuppressWarnings("SameParameterValue")
  private LibraryOrderEntry assertSingleLibraryOrderEntry(String moduleName, String depName) {
    GradleImportingTestFixture importing = importingFixture.get();
    List<LibraryOrderEntry> moduleLibDeps = importing.getModuleLibDeps(moduleName, depName);
    assertThat(moduleLibDeps).hasSize(1);
    return moduleLibDeps.iterator().next();
  }

  private void runTask(String task) throws ExecutionException, InterruptedException {
    GradleImportingTestFixture importing = importingFixture.get();
    ExternalSystemTaskExecutionSettings settings = new ExternalSystemTaskExecutionSettings();
    settings.setTaskNames(Collections.singletonList(task));
    settings.setExternalProjectPath(importing.getProjectPath());
    settings.setExternalSystemIdString(GradleConstants.SYSTEM_ID.toString());

    CompletableFuture<Boolean> taskResult = new CompletableFuture<>();
    TaskExecutionSpec spec = TaskExecutionSpec.create()
      .withProject(importing.getProject())
      .withSystemId(GradleConstants.SYSTEM_ID)
      .withSettings(settings)
      .withCallback(taskResult)
      .withProgressExecutionMode(ProgressExecutionMode.IN_BACKGROUND_ASYNC)
      .build();
    ExternalSystemUtil.runTask(spec);
    assertTrue(taskResult.get(), String.format("Gradle task '%s' execution failed", task));
  }

  private static void checkIfSourcesOrJavadocsCanBeAttached(String binaryPath,
                                                            Ref<Boolean> sourceFound,
                                                            Ref<Boolean> docFound) throws IOException {
    Path binaryFileParent = Paths.get(binaryPath).getParent();
    Path grandParentFile = binaryFileParent.getParent();
    Files.walkFileTree(grandParentFile, EnumSet.noneOf(FileVisitOption.class), 2, new SimpleFileVisitor<>() {
      @Override
      public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
        if (binaryFileParent.equals(dir)) {
          return FileVisitResult.SKIP_SUBTREE;
        }
        return super.preVisitDirectory(dir, attrs);
      }

      @Override
      public FileVisitResult visitFile(Path sourceCandidate, BasicFileAttributes attrs) throws IOException {
        if (!sourceCandidate.getParent().getParent().equals(grandParentFile)) {
          return FileVisitResult.SKIP_SIBLINGS;
        }
        if (attrs.isRegularFile()) {
          String candidateFileName = sourceCandidate.getFileName().toString();
          if (!sourceFound.get() && endsWith(candidateFileName, "-sources.jar")) {
            sourceFound.set(true);
          }
          else if (!docFound.get() && endsWith(candidateFileName, "-javadoc.jar")) {
            docFound.set(true);
          }
        }
        if (sourceFound.get() && docFound.get()) {
          return FileVisitResult.TERMINATE;
        }
        return super.visitFile(sourceCandidate, attrs);
      }
    });
  }
}
