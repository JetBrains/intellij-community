// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.compiler;

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource;
import com.intellij.gradle.testFramework.annotations.TargetVersions;
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture;
import com.intellij.gradle.testFramework.importing.TestGradleBuildScriptBuilder;
import com.intellij.openapi.roots.OrderEnumerator;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.task.ProjectTaskContext;
import com.intellij.task.ProjectTaskListener;
import com.intellij.task.ProjectTaskManager;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.PathUtil;
import com.intellij.util.PathsList;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.messages.MessageBusConnection;
import org.assertj.core.api.Assertions;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static com.intellij.gradle.testFramework.importing.GradleImportingFixtures.gradleImportingFixture;
import static com.intellij.util.PathUtil.toSystemDependentName;
import static java.util.Arrays.asList;
import static org.jetbrains.plugins.gradle.compiler.GradleCompilingFixtures.gradleCompilingFixture;

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
public class GradleDelegatedBuildTest {

  private final TestFixture<GradleImportingTestFixture> importingFixture;
  private final TestFixture<GradleCompilingTestFixture> compilingFixture;
  private GradleImportingTestFixture importing;
  private GradleCompilingTestFixture compiling;

  public GradleDelegatedBuildTest(String gradleVersion) {
    importingFixture = gradleImportingFixture(gradleVersion);
    compilingFixture = gradleCompilingFixture(importingFixture, GradleCompilingMode.DELEGATED);
  }

  @BeforeEach
  void initFixtures() {
    importing = importingFixture.get();
    compiling = compilingFixture.get();
  }
  @Test
  public void testDependentModulesOutputRefresh() throws Exception {
    importing.createSettingsFile("include 'api', 'impl' ");

    importing.createProjectSubFile("src/main/resources/dir/file.properties");
    importing.createProjectSubFile("src/test/resources/dir/file-test.properties");

    importing.createProjectSubFile("api/src/main/resources/dir/file-api.properties");
    importing.createProjectSubFile("api/src/test/resources/dir/file-api-test.properties");

    importing.createProjectSubFile("impl/src/main/resources/dir/file-impl.properties");
    importing.createProjectSubFile("impl/src/test/resources/dir/file-impl-test.properties");
    TestGradleBuildScriptBuilder builder = importing.createBuildScriptBuilder();
    importing.importProject(
      builder
        .allprojects(TestGradleBuildScriptBuilder::withJavaPlugin)
        .addImplementationDependency(builder.project(":api"))
        .project(":api", p -> {
          p.addImplementationDependency(p.project(":impl"));
        })
        .generate()
    );
    importing.assertModules("project", "project.main", "project.test",
                  "project.api", "project.api.main", "project.api.test",
                  "project.impl", "project.impl.main", "project.impl.test");


    VfsTestUtil.syncRefresh();
    PathsList pathsBeforeMake = new PathsList();
    OrderEnumerator.orderEntries(importing.getModule("project.main")).withoutSdk().recursively().runtimeOnly().classes()
      .collectPaths(pathsBeforeMake);
    Assertions.assertThat(pathsBeforeMake.getPathList()).isEmpty();

    importing.compileModules("project.main");
    PathsList pathsAfterMake = new PathsList();
    OrderEnumerator.orderEntries(importing.getModule("project.main")).withoutSdk().recursively().runtimeOnly().classes().collectPaths(pathsAfterMake);
    Assertions.assertThat(pathsAfterMake.getPathList()).containsExactlyInAnyOrder(toSystemDependentName(importing.path("build/resources/main")),
                       toSystemDependentName(importing.path("api/build/resources/main")),
                       toSystemDependentName(importing.path("impl/build/resources/main")));

    compiling.assertCopied("build/resources/main/dir/file.properties");
    compiling.assertNotCopied("build/resources/test/dir/file-test.properties");

    compiling.assertCopied("api/build/resources/main/dir/file-api.properties");
    compiling.assertNotCopied("api/build/resources/test/dir/file-api-test.properties");

    compiling.assertCopied("impl/build/resources/main/dir/file-impl.properties");
    compiling.assertNotCopied("impl/build/resources/test/dir/file-impl-test.properties");
  }

  @Test
  @TargetVersions("8.0+")
  public void testDelegationBuildsBuildSrc() throws IOException {
    var buildPath = "build/classes/java";

    importing.createProjectSubFile("settings.gradle", importing.settingsScript(
      it -> it.setProjectName("project")
    ));
    importing.createProjectSubFile("build.gradle", importing.script(
      it -> it.withJavaPlugin()
        .withJUnit()
    ));
    importing.createProjectSubFile("buildSrc/build.gradle", importing.script(
      it -> it.withJavaPlugin()
        .withJUnit()
    ));
    importing.importProject();
    importing.assertModules("project", "project.main", "project.test",
                  "project.buildSrc", "project.buildSrc.main", "project.buildSrc.test");

    importing.createProjectSubFile("buildSrc/src/main/java/org/example/Main.java", """
        package org.example;
        
        public class Main {
        
          public static void main(String[] args) {
            sayHello();
          }
        
          public static void sayHello() {
            System.out.println("Hello!");
          }
        }
      """);
    importing.createProjectSubFile("buildSrc/src/test/java/org/example/TestCase.java", """
        package org.example;
        
        import org.junit.jupiter.api.Test;
        
        public class TestCase {
        
          @Test
          public void test() {
            System.out.println("Test!");
            Main.sayHello();
          }
        }
      """);

    Assertions.assertThat(new File(importing.getProjectPath(), "buildSrc/" + buildPath + "/main/org/example/Main.class")).doesNotExist();
    Assertions.assertThat(new File(importing.getProjectPath(), "buildSrc/" + buildPath + "/test/org/example/TestCase.class")).doesNotExist();
    importing.compileModules("project.buildSrc.test");
    Assertions.assertThat(new File(importing.getProjectPath(), "buildSrc/" + buildPath + "/main/org/example/Main.class")).exists();
    Assertions.assertThat(new File(importing.getProjectPath(), "buildSrc/" + buildPath + "/test/org/example/TestCase.class")).exists();
  }

  @Test
  public void testDirtyOutputPathsCollection() throws Exception {
    doTestDirtyOutputCollection(false);
  }

  @Test
  public void testDirtyOutputPathsCollectionWithBuildCacheEnabled() throws Exception {
    doTestDirtyOutputCollection(true);
  }

  @Test
  public void testSourceSetsWithNamesContainingSpacesAndHyphens() throws Exception {
    importing.createProjectSubFile("src/main/java/App.java", "public class App {}");
    importing.createProjectSubFile("src/main/resources/dir/file.properties");

    importing.createProjectSubFile("src/test/java/Test.java", "public class Test {}");
    importing.createProjectSubFile("src/test/resources/dir/file-test.properties");

    importing.createProjectSubFile("src/integration-test/java/IntegrationTest.java", "public class IntegrationTest {}");
    importing.createProjectSubFile("src/integration-test/resources/dir/file-integrationTest.properties");

    importing.createProjectSubFile("src/anotherSourceSet/java/AnotherSourceSet.java", "public class AnotherSourceSet {}");
    importing.createProjectSubFile("src/anotherSourceSet/resources/dir/file-anotherSourceSet.properties");

    importing.createProjectSubFile("src/another cool name/java/Spaces.java", "public class Spaces {}");
    importing.createProjectSubFile("src/another cool name/resources/dir/file-Spaces.properties");

    importing.importProject(
      """
        apply plugin: 'java'

        sourceSets {
          'integration-test' {}
          anotherSourceSet {}
          'another cool name' {}
        }
        """
    );
    importing.assertModules("project", "project.main", "project.test",
                  "project.integration-test",
                  "project.anotherSourceSet",
                  "project.another_cool_name");
    importing.compileModules("project.main", "project.test", "project.integration-test", "project.anotherSourceSet", "project.another_cool_name");

    compiling.assertCopied("build/classes/java/main/App.class");
    compiling.assertNotCopied("build/classes/java/test/AppTest.class");
    compiling.assertCopied("build/classes/java/integration-test/IntegrationTest.class");
    compiling.assertCopied("build/classes/java/anotherSourceSet/AnotherSourceSet.class");
    compiling.assertCopied("build/classes/java/another cool name/Spaces.class");

    compiling.assertCopied("build/resources/main/dir/file.properties");
    compiling.assertCopied("build/resources/test/dir/file-test.properties");
    compiling.assertCopied("build/resources/integration-test/dir/file-integrationTest.properties");
    compiling.assertCopied("build/resources/anotherSourceSet/dir/file-anotherSourceSet.properties");
    compiling.assertCopied("build/resources/another cool name/dir/file-Spaces.properties");
  }

  private void doTestDirtyOutputCollection(boolean enableBuildCache) throws IOException {
    importing.createSettingsFile("include 'api', 'impl' ");
    if (enableBuildCache) {
      importing.createProjectSubFile("gradle.properties",
                           "org.gradle.caching=true");
    }

    VirtualFile appFile = importing.createProjectSubFile("src/main/java/my/pack/App.java",
                                               """
                                                 package my.pack;
                                                 public class App {
                                                   public int method() { return 42; }}""");
    importing.createProjectSubFile("src/test/java/my/pack/AppTest.java",
                         """
                           package my.pack;
                           public class AppTest {
                             public void test() { new App().method(); }}""");

    importing.createProjectSubFile("api/src/main/java/my/pack/Api.java",
                         """
                           package my.pack;
                           public class Api {
                             public int method() { return 42; }}""");
    importing.createProjectSubFile("api/src/test/java/my/pack/ApiTest.java",
                         "package my.pack;\n" +
                         "public class ApiTest {}");

    importing.createProjectSubFile("impl/src/main/java/my/pack/Impl.java",
                         """
                           package my.pack;
                           import my.pack.Api;
                           public class Impl extends Api {}""");
    importing.createProjectSubFile("impl/src/test/java/my/pack/ImplTest.java",
                         """
                           package my.pack;
                           import my.pack.ApiTest;
                           public class ImplTest extends ApiTest {}""");

    importing.importProject(importing.script(it -> {
      it.allprojects(TestGradleBuildScriptBuilder::withJavaPlugin)
        .addImplementationDependency(it.project(":impl"))
        .project(":impl", p -> {
          p.addImplementationDependency(p.project(":api"));
        });
    }));
    importing.assertModules("project", "project.main", "project.test",
                  "project.api", "project.api.main", "project.api.test",
                  "project.impl", "project.impl.main", "project.impl.test");

    List<String> dirtyOutputRoots = new ArrayList<>();

    MessageBusConnection connection = importing.getProject().getMessageBus().connect(importing.getTestRootDisposable());
    connection.subscribe(ProjectTaskListener.TOPIC, new ProjectTaskListener() {
      @Override
      public void started(@NotNull ProjectTaskContext context) {
        context.setCollectionOfGeneratedFilesEnabled(true);
      }

      @Override
      public void finished(@NotNull ProjectTaskManager.Result result) {
        result.getContext().getDirtyOutputPaths()
          .ifPresent(paths -> dirtyOutputRoots.addAll(ContainerUtil.map(paths, PathUtil::toSystemIndependentName)));
      }
    });

    importing.compileModules("project.main");

    List<String> expected = new ArrayList<>(List.of(importing.path("build/classes/java/main"),
                                    importing.path("api/build/classes/java/main"),
                                    importing.path("impl/build/classes/java/main"),
                                    importing.path("api/build/libs/api.jar"),
                                    importing.path("impl/build/libs/impl.jar"),
                                    importing.path("build/generated/sources/annotationProcessor/java/main"),
                                    importing.path("api/build/generated/sources/annotationProcessor/java/main"),
                                    importing.path("impl/build/generated/sources/annotationProcessor/java/main")));

    if (importing.isGradleAtLeast("6.3")) {
      expected.addAll(asList(importing.path("build/generated/sources/headers/java/main"),
                             importing.path("api/build/generated/sources/headers/java/main"),
                             importing.path("impl/build/generated/sources/headers/java/main")));
    }

    if (importing.isGradleAtLeast("7.1")) {
      expected.addAll(asList(importing.path("build/tmp/compileJava/previous-compilation-data.bin"),
                             importing.path("api/build/tmp/compileJava/previous-compilation-data.bin"),
                             importing.path("impl/build/tmp/compileJava/previous-compilation-data.bin")));
    }

    Assertions.assertThat(dirtyOutputRoots)
      .containsExactlyInAnyOrderElementsOf(expected);

    compiling.assertCopied("build/classes/java/main/my/pack/App.class");
    compiling.assertNotCopied("build/classes/java/test/my/pack/AppTest.class");

    compiling.assertCopied("api/build/classes/java/main/my/pack/Api.class");
    compiling.assertNotCopied("api/build/classes/java/test/my/pack/ApiTest.class");

    compiling.assertCopied("impl/build/classes/java/main/my/pack/Impl.class");
    compiling.assertNotCopied("impl/build/classes/java/test/my/pack/ImplTest.class");

    //----check incremental make and build dependant module----//
    dirtyOutputRoots.clear();
    importing.setFileContent(appFile, """
      package my.pack;
      public class App {
        public int method() { return 42; }  public int methodX() { return 42; }}""", false);
    importing.compileModules("project.test");

    expected = new ArrayList<>(List.of(importing.path("build/classes/java/main"),
                       importing.path("build/classes/java/test"),
                       importing.path("build/generated/sources/annotationProcessor/java/main"),
                       importing.path("build/generated/sources/annotationProcessor/java/test")));

    if (importing.isGradleAtLeast("6.3")) {
      expected.addAll(asList(importing.path("build/generated/sources/headers/java/main"),
                             importing.path("build/generated/sources/headers/java/test")));
    }

    if (importing.isGradleAtLeast("7.1")) {
      expected.addAll(asList(importing.path("build/tmp/compileTestJava/previous-compilation-data.bin"),
                             importing.path("build/tmp/compileJava/previous-compilation-data.bin")));
    }

    Assertions.assertThat(dirtyOutputRoots)
      .containsExactlyInAnyOrderElementsOf(expected);

    compiling.assertCopied("build/classes/java/main/my/pack/App.class");
    compiling.assertCopied("build/classes/java/test/my/pack/AppTest.class");

    compiling.assertCopied("api/build/classes/java/main/my/pack/Api.class");
    compiling.assertNotCopied("api/build/classes/java/test/my/pack/ApiTest.class");

    compiling.assertCopied("impl/build/classes/java/main/my/pack/Impl.class");
    compiling.assertNotCopied("impl/build/classes/java/test/my/pack/ImplTest.class");

    //----check reverted change -> related build result can be obtained by Gradle from cache ---//
    dirtyOutputRoots.clear();
    importing.setFileContent(appFile, """
      package my.pack;
      public class App {
        public int method() { return 42; }}""", false);
    importing.compileModules("project.test");
    GradleImportingTestFixture.assertUnorderedElementsAreEqual(dirtyOutputRoots, expected);
  }
}
