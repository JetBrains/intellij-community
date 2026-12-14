// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.plugins.gradle.compiler;

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource;
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture;
import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;

import java.io.IOException;

import static com.intellij.gradle.testFramework.importing.GradleImportingFixtures.gradleImportingFixture;
import static org.jetbrains.plugins.gradle.compiler.GradleCompilingFixtures.gradleCompilingFixture;

/**
 * @author Vladislav.Soroka
 */
@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
public class GradleJpsResourceProcessingTest {

  private final TestFixture<GradleImportingTestFixture> importingFixture;
  private final TestFixture<GradleCompilingTestFixture> compilingFixture;
  private GradleImportingTestFixture importing;
  private GradleCompilingTestFixture compiling;

  public GradleJpsResourceProcessingTest(String gradleVersion) {
    importingFixture = gradleImportingFixture(gradleVersion);
    compilingFixture = gradleCompilingFixture(importingFixture, GradleCompilingMode.JPS);
  }

  @BeforeEach
  void initFixtures() {
    importing = importingFixture.get();
    compiling = compilingFixture.get();
  }

  @Test
  public void testBasicResourceCopying() throws Exception {
    importing.createProjectSubFile("src/main/resources/dir/file.properties");
    importing.createProjectSubFile("src/test/resources/dir/file-test.properties");
    importing.importProject(
      "apply plugin: 'java'"
    );
    importing.assertModules("project", "project.main", "project.test");
    importing.compileModules("project.main", "project.test");

    compiling.assertCopied("out/production/resources/dir/file.properties");
    compiling.assertCopied("out/test/resources/dir/file-test.properties");
  }

  @Test
  public void testBasicResourceCopying_MergedProject() throws Exception {
    importing.createProjectSubFile("src/main/resources/dir/file.properties");
    importing.createProjectSubFile("src/test/resources/dir/file-test.properties");
    importing.importProjectUsingSingeModulePerGradleProject(
      "apply plugin: 'java'"
    );
    importing.assertModules("project");
    importing.compileModules("project");

    compiling.assertCopied("out/production/resources/dir/file.properties");
    compiling.assertCopied("out/test/resources/dir/file-test.properties");
  }

  @Test
  public void testResourceCopyingFromSourcesFolder() throws Exception {
    importing.createProjectSubFile("src/main/resources/dir/file.properties");
    importing.createProjectSubFile("src/test/resources/dir/file-test.properties");
    importing.createProjectSubFile("src/main/java/file.txt");
    importing.importProject(
      """
        apply plugin: 'java'
        sourceSets {
          main {
            resources.srcDir file('src/main/java')
          }
        }"""
    );
    importing.assertModules("project", "project.main", "project.test");
    importing.compileModules("project.main", "project.test");

    compiling.assertCopied("out/production/resources/dir/file.properties");
    compiling.assertCopied("out/test/resources/dir/file-test.properties");
    compiling.assertCopied("out/production/resources/file.txt");
  }

  @Test
  public void testResourceCopyingFromSourcesFolder_MergedProject() throws Exception {
    importing.createProjectSubFile("src/main/resources/dir/file.properties");
    importing.createProjectSubFile("src/test/resources/dir/file-test.properties");
    importing.createProjectSubFile("src/main/java/file.txt");
    importing.importProjectUsingSingeModulePerGradleProject(
      """
        apply plugin: 'java'
        sourceSets {
          main {
            resources.srcDir file('src/main/java')
          }
        }"""
    );
    importing.assertModules("project");
    importing.compileModules("project");

    compiling.assertCopied("out/production/resources/dir/file.properties");
    compiling.assertCopied("out/test/resources/dir/file-test.properties");
    compiling.assertCopied("out/production/resources/file.txt");
  }

  @Test
  public void testResourceProcessingWithIdeaPluginCustomization() throws Exception {
    importing.createProjectSubFile("src/main/resources/dir/file.properties");
    importing.createProjectSubFile("src/test/resources/dir/file-test.properties");
    importing.importProject(
      """
        apply plugin: 'java'
        apply plugin: 'idea'
        idea {
          module {
            inheritOutputDirs = false
            outputDir = file('muchBetterOutputDir')
            testOutputDir = file('muchBetterTestOutputDir')
          }
        }"""
    );
    importing.assertModules("project", "project.main", "project.test");
    importing.compileModules("project.main", "project.test");

    compiling.assertCopied("muchBetterOutputDir/dir/file.properties");
    compiling.assertCopied("muchBetterTestOutputDir/dir/file-test.properties");
  }

  @Test
  public void testResourceProcessingWithIdeaPluginCustomization_Merged() throws Exception {
    importing.createProjectSubFile("src/main/resources/dir/file.properties");
    importing.createProjectSubFile("src/test/resources/dir/file-test.properties");
    importing.importProjectUsingSingeModulePerGradleProject(
      """
        apply plugin: 'java'
        apply plugin: 'idea'
        idea {
          module {
            inheritOutputDirs = false
            outputDir = file('muchBetterOutputDir')
            testOutputDir = file('muchBetterTestOutputDir')
          }
        }"""
    );
    importing.assertModules("project");
    importing.compileModules("project");

    compiling.assertCopied("muchBetterOutputDir/dir/file.properties");
    compiling.assertCopied("muchBetterTestOutputDir/dir/file-test.properties");
  }

  @Test
  public void testIncludesAndExcludesInSourceSets() throws Exception {
    createFilesForIncludesAndExcludesTest();

    importing.importProject(
      """
        apply plugin: 'java'

        sourceSets {
          main {
            resources {
              include '**/*.yyy'
              include '**/*.xxx'
              exclude 'dir/*.yyy'
              exclude '*.xxx'
            }
          }
          test {
            resources {
              include '**/*.yyy'
              include '**/*.xxx'
              exclude 'dir/*.yyy'
              exclude '*.xxx'
            }
          }
        }"""
    );
    importing.assertModules("project", "project.main", "project.test");
    importing.compileModules("project.main", "project.test");

    assertCopiedResources();
  }

  @Test
  public void testIncludesAndExcludesInSourceSets_MergedProject() throws Exception {
    createFilesForIncludesAndExcludesTest();

    importing.importProjectUsingSingeModulePerGradleProject(
      """
        apply plugin: 'java'

        sourceSets {
          main {
            resources {
              include '**/*.yyy'
              include '**/*.xxx'
              exclude 'dir/*.yyy'
              exclude '*.xxx'
            }
          }
          test {
            resources {
              include '**/*.yyy'
              include '**/*.xxx'
              exclude 'dir/*.yyy'
              exclude '*.xxx'
            }
          }
        }"""
    );
    importing.assertModules("project");
    importing.compileModules("project");

    assertCopiedResources();
  }

  @Test
  public void testIncludesAndExcludesInAllSourceSets() throws Exception {
    createFilesForIncludesAndExcludesTest();

    importing.importProject(
      """
        apply plugin: 'java'

        sourceSets.all {
          resources {
            include '**/*.yyy'
            include '**/*.xxx'
            exclude 'dir/*.yyy'
            exclude '*.xxx'
          }
        }"""
    );
    importing.assertModules("project", "project.main", "project.test");
    importing.compileModules("project.main", "project.test");

    assertCopiedResources();
  }

  @Test
  public void testIncludesAndExcludesInAllSourceSets_MergedProject() throws Exception {
    createFilesForIncludesAndExcludesTest();

    importing.importProjectUsingSingeModulePerGradleProject(
      """
        apply plugin: 'java'

        sourceSets.all {
          resources {
            include '**/*.yyy'
            include '**/*.xxx'
            exclude 'dir/*.yyy'
            exclude '*.xxx'
          }
        }"""
    );
    importing.assertModules("project");
    importing.compileModules("project");

    assertCopiedResources();
  }

  @Test
  public void testIncludesAndExcludesInResourcesTask() throws Exception {
    createFilesForIncludesAndExcludesTest();

    importing.importProject(
      """
        apply plugin: 'java'

        processResources {
          include '**/*.yyy'
          include '**/*.xxx'
          exclude 'dir/*.yyy'
          exclude '*.xxx'
        }

        processTestResources {
          include '**/*.yyy'
          include '**/*.xxx'
          exclude 'dir/*.yyy'
          exclude '*.xxx'
        }
        """
    );
    importing.assertModules("project", "project.main", "project.test");
    importing.compileModules("project.main", "project.test");

    assertCopiedResources();
  }

  @Test
  public void testIncludesAndExcludesInResourcesTask_MergedProject() throws Exception {
    createFilesForIncludesAndExcludesTest();

    importing.importProjectUsingSingeModulePerGradleProject(
      """
        apply plugin: 'java'

        processResources {
          include '**/*.yyy'
          include '**/*.xxx'
          exclude 'dir/*.yyy'
          exclude '*.xxx'
        }

        processTestResources {
          include '**/*.yyy'
          include '**/*.xxx'
          exclude 'dir/*.yyy'
          exclude '*.xxx'
        }
        """
    );
    importing.assertModules("project");
    importing.compileModules("project");

    assertCopiedResources();
  }

  @Test
  public void testModuleWithNameTestResourceCopying() throws Exception {
    importing.createProjectSubFile("bar/foo/src/main/resources/dir/file.properties");
    importing.createProjectSubFile("bar/foo/src/test/resources/dir/file-test.properties");
    importing.createProjectSubFile("bar/test/src/main/resources/dir/file.properties");
    importing.createProjectSubFile("bar/test/src/test/resources/dir/file-test.properties");
    importing.createSettingsFile("include ':bar:foo'\n" +
                       "include ':bar:test'");

    importing.importProjectUsingSingeModulePerGradleProject(
      """
        subprojects {
          apply plugin: 'java'
        }
        """
    );
    importing.assertModules("project", "project.bar", "project.bar.foo", "project.bar.test");
    importing.compileModules("project", "project.bar", "project.bar.foo", "project.bar.test");

    compiling.assertCopied("bar/foo/out/production/resources/dir/file.properties");
    compiling.assertCopied("bar/foo/out/test/resources/dir/file-test.properties");
    compiling.assertCopied("bar/test/out/production/resources/dir/file.properties");
    compiling.assertCopied("bar/test/out/test/resources/dir/file-test.properties");
  }

  @Test
  public void testSourceSetCompilationDefault() throws Exception {
    importing.createProjectSubFile("src/main/java/App.java", "public class App {}");
    importing.createProjectSubFile("src/main/resources/dir/file.properties");

    importing.createProjectSubFile("src/test/java/Test.java", "public class Test {}");
    importing.createProjectSubFile("src/test/resources/dir/file-test.properties");

    importing.createProjectSubFile("src/integrationTest/java/IntegrationTest.java", "public class IntegrationTest {}");
    importing.createProjectSubFile("src/integrationTest/resources/dir/file-integrationTest.properties");

    importing.importProject(
      """
        apply plugin: 'java'

        sourceSets {
          integrationTest
        }
        """
    );
    importing.assertModules("project", "project.main", "project.test", "project.integrationTest");

    importing.assertSourceRoots("project.main", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"))
    );
    importing.assertSourceRoots("project.test", it -> it
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"))
    );
    importing.assertSourceRoots("project.integrationTest", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/integrationTest/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/integrationTest/resources"))
    );

    importing.compileModules("project.main", "project.test", "project.integrationTest");

    compiling.assertCopied("out/production/classes/App.class");
    compiling.assertCopied("out/production/resources/dir/file.properties");
    compiling.assertCopied("out/test/resources/dir/file-test.properties");
    compiling.assertCopied("out/test/classes/Test.class");
    compiling.assertCopied("out/integrationTest/resources/dir/file-integrationTest.properties");
    compiling.assertCopied("out/integrationTest/classes/IntegrationTest.class");
  }

  @Test
  public void testSourceSetCompilationCustomOut() throws Exception {
    importing.createProjectSubFile("src/main/java/App.java", "public class App {}");
    importing.createProjectSubFile("src/main/resources/dir/file.properties");

    importing.createProjectSubFile("src/test/java/Test.java", "public class Test {}");
    importing.createProjectSubFile("src/test/resources/dir/file-test.properties");

    importing.createProjectSubFile("src/integrationTest/java/IntegrationTest.java", "public class IntegrationTest {}");
    importing.createProjectSubFile("src/integrationTest/resources/dir/file-integrationTest.properties");

    importing.importProject(
      """
        apply plugin: 'java'

        sourceSets {
          integrationTest
        }

        apply plugin: 'idea'
        idea {
          module {
            inheritOutputDirs = false
            outputDir = project.file('muchBetterOutputDir')
          }
        }"""
    );
    importing.assertModules("project", "project.main", "project.test", "project.integrationTest");

    importing.assertSourceRoots("project.main", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"))
    );
    importing.assertSourceRoots("project.test", it -> it
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"))
    );
    importing.assertSourceRoots("project.integrationTest", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/integrationTest/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/integrationTest/resources"))
    );

    importing.compileModules("project.main", "project.test", "project.integrationTest");

    compiling.assertCopied("muchBetterOutputDir/App.class");
    compiling.assertCopied("muchBetterOutputDir/dir/file.properties");

    compiling.assertCopied("out/test/classes/Test.class");
    compiling.assertCopied("out/test/resources/dir/file-test.properties");

    compiling.assertCopied("muchBetterOutputDir/IntegrationTest.class");
    compiling.assertCopied("muchBetterOutputDir/dir/file-integrationTest.properties");
  }

  @Test
  public void testSourceSetCompilationCustomTestOut() throws Exception {
    importing.createProjectSubFile("src/main/java/App.java", "public class App {}");
    importing.createProjectSubFile("src/main/resources/dir/file.properties");

    importing.createProjectSubFile("src/test/java/Test.java", "public class Test {}");
    importing.createProjectSubFile("src/test/resources/dir/file-test.properties");

    importing.createProjectSubFile("src/integrationTest/java/IntegrationTest.java", "public class IntegrationTest {}");
    importing.createProjectSubFile("src/integrationTest/resources/dir/file-integrationTest.properties");

    importing.importProject(
      """
        apply plugin: 'java'

        sourceSets {
          integrationTest
        }

        apply plugin: 'idea'
        idea {
          module {
            inheritOutputDirs = false
            testOutputDir = project.file('muchBetterTestOutputDir')
          }
        }"""
    );
    importing.assertModules("project", "project.main", "project.test", "project.integrationTest");

    importing.assertSourceRoots("project.main", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"))
    );
    importing.assertSourceRoots("project.test", it -> it
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"))
    );
    importing.assertSourceRoots("project.integrationTest", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/integrationTest/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/integrationTest/resources"))
    );

    importing.compileModules("project.main", "project.test", "project.integrationTest");

    compiling.assertCopied("out/production/classes/App.class");
    compiling.assertCopied("out/production/resources/dir/file.properties");
    compiling.assertCopied("muchBetterTestOutputDir/dir/file-test.properties");
    compiling.assertCopied("muchBetterTestOutputDir/Test.class");
    compiling.assertCopied("out/integrationTest/resources/dir/file-integrationTest.properties");
    compiling.assertCopied("out/integrationTest/classes/IntegrationTest.class");
  }

  @Test
  public void testTestRelatedSourceSetCompilation() throws Exception {
    importing.createProjectSubFile("src/main/java/App.java", "public class App {}");
    importing.createProjectSubFile("src/main/resources/dir/file.properties");

    importing.createProjectSubFile("src/test/java/Test.java", "public class Test {}");
    importing.createProjectSubFile("src/test/resources/dir/file-test.properties");

    importing.createProjectSubFile("src/integrationTest/java/IntegrationTest.java", "public class IntegrationTest {}");
    importing.createProjectSubFile("src/integrationTest/resources/dir/file-integrationTest.properties");

    String testRoots = importing.isGradleAtLeast("7.4")
                       ? """
                       testSources.from(project.sourceSets.integrationTest.java.srcDirs)
                       testSources.from(project.sourceSets.integrationTest.resources.srcDirs)
                       """
                       : """
                       testSourceDirs += project.sourceSets.integrationTest.java.srcDirs
                       testSourceDirs += project.sourceSets.integrationTest.resources.srcDirs
                       """;

    importing.importProject(
      """
        apply plugin: 'java'

        sourceSets {
          integrationTest
        }

        apply plugin: 'idea'
        idea {
          module {
            inheritOutputDirs = false
            %s
          }
        }""".formatted(testRoots)
    );
    importing.assertModules("project", "project.main", "project.test", "project.integrationTest");

    importing.assertSourceRoots("project.main", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"))
    );
    importing.assertSourceRoots("project.test", it -> it
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"))
    );
    importing.assertSourceRoots("project.integrationTest", it -> it
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/integrationTest/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/integrationTest/resources"))
    );

    importing.compileModules("project.main", "project.test", "project.integrationTest");

    compiling.assertCopied("out/production/classes/App.class");
    compiling.assertCopied("out/production/resources/dir/file.properties");
    compiling.assertCopied("out/test/resources/dir/file-test.properties");
    compiling.assertCopied("out/test/classes/Test.class");
    compiling.assertCopied("out/integrationTest/resources/dir/file-integrationTest.properties");
    compiling.assertCopied("out/integrationTest/classes/IntegrationTest.class");
  }

  private void createFilesForIncludesAndExcludesTest() throws IOException {
    importing.createProjectSubFile("src/main/resources/dir/file.xxx");
    importing.createProjectSubFile("src/main/resources/dir/file.yyy");
    importing.createProjectSubFile("src/main/resources/file.xxx");
    importing.createProjectSubFile("src/main/resources/file.yyy");
    importing.createProjectSubFile("src/main/resources/file.zzz");

    importing.createProjectSubFile("src/test/resources/dir/file.xxx");
    importing.createProjectSubFile("src/test/resources/dir/file.yyy");
    importing.createProjectSubFile("src/test/resources/file.xxx");
    importing.createProjectSubFile("src/test/resources/file.yyy");
    importing.createProjectSubFile("src/test/resources/file.zzz");
  }

  private void assertCopiedResources() {
    // assert production resources
    compiling.assertCopied("out/production/resources/dir/file.xxx");
    compiling.assertCopied("out/production/resources/file.yyy");
    compiling.assertNotCopied("out/production/resources/dir/file.yyy");
    compiling.assertNotCopied("out/production/resources/file.xxx");
    compiling.assertNotCopied("out/production/resources/file.zzz");

    // assert test resources
    compiling.assertCopied("out/test/resources/dir/file.xxx");
    compiling.assertCopied("out/test/resources/file.yyy");
    compiling.assertNotCopied("out/test/resources/dir/file.yyy");
    compiling.assertNotCopied("out/test/resources/file.xxx");
    compiling.assertNotCopied("out/test/resources/file.zzz");
  }
}
