// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing;

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource;
import com.intellij.gradle.testFramework.annotations.TargetVersions;
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture;
import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType;
import com.intellij.openapi.externalSystem.service.project.manage.SourceFolderManager;
import com.intellij.openapi.externalSystem.service.project.manage.SourceFolderManagerImpl;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.ModifiableRootModel;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.SourceFolder;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.jps.model.java.JavaSourceRootType;
import org.jetbrains.jps.model.module.JpsModuleSourceRootType;
import org.jetbrains.plugins.gradle.service.project.data.GradleExcludeBuildFilesDataService;
import org.jetbrains.plugins.gradle.settings.GradleSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;

import java.io.File;
import java.io.IOException;

import static com.intellij.codeInsight.multiverse.CodeInsightContexts.isSharedSourceSupportEnabled;
import static com.intellij.gradle.testFramework.importing.GradleImportingFixtures.gradleImportingFixture;
import static com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil.doWriteAction;

/**
 * @author Vladislav.Soroka
 */
@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
public class GradleFoldersImportingTest {

  private final TestFixture<GradleImportingTestFixture> importingFixture;

  public GradleFoldersImportingTest(String gradleVersion) {
    importingFixture = gradleImportingFixture(gradleVersion);
  }

  @Test
  public void testUnsupportedTypesInDsl() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.importProject(
      """
        import org.gradle.api.internal.FactoryNamedDomainObjectContainer;
        import org.gradle.internal.reflect.Instantiator;
        class MyObj implements Named {
          String myName;
          public MyObj(String name) {
            myName = namse
          }
        
          public String getName() {
            return myName
          }
        }
        project.extensions.create(
                        "sourceSets",
                        FactoryNamedDomainObjectContainer,
                        MyObj,
                        services.get(Instantiator),
                       {action -> }
                )
        sourceSets {
         println "Hello World!"
        }
        """
    );
  }

  @Test
  public void testImportBaseJavaProjectInNonDelegatedAndModulePerSourceSetModes() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    createDefaultDirs();
    importing.createProjectSubFile("build.gradle", "apply plugin: 'java'");

    importing.getCurrentExternalProjectSettings().setDelegatedBuild(false);
    importing.getCurrentExternalProjectSettings().setResolveModulePerSourceSet(true);
    importing.importProject();

    importing.assertModules("project", "project.main", "project.test");

    importing.assertNoExcludePatterns("project", "build.gradle");
    importing.assertExcludes("project", ".gradle", "build", "out");

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertNoSourceRoots("project");

    importing.assertContentRoots("project.main", importing.path("src/main"));
    importing.assertSourceRoots("project.main", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"))
    );

    importing.assertContentRoots("project.test", importing.path("src/test"));
    importing.assertSourceRoots("project.test", it -> it
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"))
    );

    importing.assertModuleOutputs("project.main", importing.path("out/production/classes"), importing.path("out/production/resources"));
    importing.assertModuleOutput("project.main", importing.path("out/production/classes"), "");

    importing.assertModuleOutputs("project.test", importing.path("out/test/classes"), importing.path("out/test/resources"));
    importing.assertModuleOutput("project.test", "", importing.path("out/test/classes"));
  }

  @Test
  public void testImportBaseJavaProjectInNonDelegatedAndModulePerProjectModes() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    createDefaultDirs();
    importing.createProjectSubFile("build.gradle", "apply plugin: 'java'");

    importing.getCurrentExternalProjectSettings().setDelegatedBuild(false);
    importing.getCurrentExternalProjectSettings().setResolveModulePerSourceSet(false);
    importing.importProject();

    importing.assertModules("project");

    importing.assertExcludes("project", ".gradle", "build", "out");

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertSourceRoots("project", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"))
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"))
    );

    importing.assertModuleOutputs("project",
                        importing.path("out/production/classes"),
                        importing.path("out/production/resources"),
                        importing.path("out/test/classes"),
                        importing.path("out/test/resources"));
    importing.assertModuleOutput("project",
                       importing.path("out/production/classes"),
                       importing.path("out/test/classes"));
  }

  @Test
  public void testImportBaseJavaProjectInDelegatedAndModulePerProjectModes() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    createDefaultDirs();
    importing.createProjectSubFile("build.gradle", "apply plugin: 'java'");

    importing.getCurrentExternalProjectSettings().setDelegatedBuild(true);
    importing.getCurrentExternalProjectSettings().setResolveModulePerSourceSet(false);
    importing.importProject();

    importing.assertModules("project");

    importing.assertExcludes("project", ".gradle", "build");

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertSourceRoots("project", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"))
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"))
    );

    importing.assertModuleOutputs("project",
                        importing.path("build/classes/java/main"),
                        importing.path("build/resources/main"),
                        importing.path("build/classes/java/test"),
                        importing.path("build/resources/test"));
    importing.assertModuleOutput("project",
                       importing.path("build/classes/java/main"),
                       importing.path("build/classes/java/test"));
  }

  @Test
  public void testImportBaseJavaProjectInDelegatedAndModulePerSourceSetModes() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    createDefaultDirs();
    importing.createProjectSubFile("build.gradle", "apply plugin: 'java'");

    importing.getCurrentExternalProjectSettings().setDelegatedBuild(true);
    importing.getCurrentExternalProjectSettings().setResolveModulePerSourceSet(true);
    importing.importProject();

    importing.assertModules("project", "project.main", "project.test");

    importing.assertNoExcludePatterns("project", "build.gradle");
    importing.assertExcludes("project", ".gradle", "build");

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertNoSourceRoots("project");

    importing.assertContentRoots("project.main", importing.path("src/main"));
    importing.assertSourceRoots("project.main", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"))
    );

    importing.assertContentRoots("project.test", importing.path("src/test"));
    importing.assertSourceRoots("project.test", it -> it
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"))
    );

    importing.assertModuleOutputs("project.main", importing.path("build/classes/java/main"), importing.path("build/resources/main"));
    importing.assertModuleOutput("project.main", importing.path("build/classes/java/main"), "");

    importing.assertModuleOutputs("project.test", importing.path("build/classes/java/test"), importing.path("build/resources/test"));
    importing.assertModuleOutput("project.test", "", importing.path("build/classes/java/test"));
  }

  @Test
  public void testBaseJavaProjectHasNoWarnings() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    createDefaultDirs();
    importing.createProjectSubFile("gradle.properties", "org.gradle.warning.mode=fail");
    importing.importProject("apply plugin: 'java'");

    importing.assertModules("project", "project.main", "project.test");

    importing.assertNoExcludePatterns("project", "build.gradle");
    importing.assertExcludes("project", ".gradle", "build");

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertNoSourceRoots("project");

    importing.assertContentRoots("project.main", importing.path("src/main"));
    importing.assertSourceRoots("project.main", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"))
    );

    importing.assertContentRoots("project.test", importing.path("src/test"));
    importing.assertSourceRoots("project.test", it -> it
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"))
    );

    importing.assertModuleOutputs("project.main", importing.path("build/classes/java/main"), importing.path("build/resources/main"));
    importing.assertModuleOutput("project.main", importing.path("build/classes/java/main"), "");

    importing.assertModuleOutputs("project.test", importing.path("build/classes/java/test"), importing.path("build/resources/test"));
    importing.assertModuleOutput("project.test", "", importing.path("build/classes/java/test"));
  }

  @Test
  public void testCompileOutputPathCustomizedWithIdeaPlugin() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    createDefaultDirs();
    importing.createProjectSubFile("build.gradle", """
      apply plugin: 'java'
      apply plugin: 'idea'
      idea {
        module {
          outputDir = file(buildDir)
        }
      }
      """);

    importing.importProject();
    importing.assertModules("project", "project.main", "project.test");
    importing.assertModuleOutput("project.main", importing.path("build/classes/java/main"), "");
    importing.assertModuleOutput("project.test", "", importing.path("build/classes/java/test"));


    importing.getCurrentExternalProjectSettings().setDelegatedBuild(false);
    GradleSettings.getInstance(importing.getProject()).getPublisher().onBuildDelegationChange(false, importing.getProjectPath());
    importing.assertModules("project", "project.main", "project.test");
    importing.assertModuleOutput("project.main", importing.path("build"), "");
    importing.assertModuleOutput("project.test", "", importing.path("out/test/classes"));


    importing.getCurrentExternalProjectSettings().setDelegatedBuild(true);
    importing.getCurrentExternalProjectSettings().setResolveModulePerSourceSet(false);
    importing.importProject();
    importing.assertModules("project");
    importing.assertModuleOutput("project", importing.path("build"), importing.path("build/classes/java/test"));
  }

  @Test
  public void testSourceGeneratedFoldersWithIdeaPlugin() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    createDefaultDirs();
    importing.importProject(
      """
        apply plugin: 'java'
        apply plugin: 'idea'
        idea {
          module {
            generatedSourceDirs += file('src/main/java')
            generatedSourceDirs += file('src/test/java')
          }
        }"""
    );

    importing.assertModules("project", "project.main", "project.test");

    importing.assertExcludes("project", ".gradle", "build");

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertNoSourceRoots("project");

    importing.assertContentRoots("project.main", importing.path("src/main"));
    importing.assertSourceRoots("project.main", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE_GENERATED, importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"))
    );

    importing.assertContentRoots("project.test", importing.path("src/test"));
    importing.assertSourceRoots("project.test", it -> it
      .sourceRoots(ExternalSystemSourceType.TEST_GENERATED, importing.path("src/test/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"))
    );


    importing.getCurrentExternalProjectSettings().setResolveModulePerSourceSet(false);
    importing.importProject();

    importing.assertModules("project");

    importing.assertExcludes("project", ".gradle", "build");

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertSourceRoots("project", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE_GENERATED, importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"))
      .sourceRoots(ExternalSystemSourceType.TEST_GENERATED, importing.path("src/test/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"))
    );
  }

  @Test
  public void testCustomSourceSetsAreImported() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    createDefaultDirs();
    importing.createProjectSubFile("src/customSourceSet/java/G.java");

    importing.importProject("""
                    apply plugin: 'java'
                    apply plugin: 'idea'
                    
                    sourceSets {
                      customSourceSet
                    }""");

    importing.assertModules("project", "project.main", "project.test", "project.customSourceSet");

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertNoSourceRoots("project");

    importing.assertContentRoots("project.main", importing.path("src/main"));
    importing.assertSourceRoots("project.main", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"))
    );

    importing.assertContentRoots("project.test", importing.path("src/test"));
    importing.assertSourceRoots("project.test", it -> it
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"))
    );

    importing.assertContentRoots("project.customSourceSet", importing.path("src/customSourceSet"));
    importing.assertSourceRoots("project.customSourceSet", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/customSourceSet/java"))
    );


    importing.getCurrentExternalProjectSettings().setResolveModulePerSourceSet(false);
    importing.importProject();

    importing.assertModules("project");
    importing.assertSourceRoots("project", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"), importing.path("src/customSourceSet/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"))
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"))
    );
  }

  @Test
  public void testResourceFoldersWithIdeaPluginInNonJavaProject() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createProjectSubDirs("python/src", "python/test", "python/resources");

    String testRoots = importing.isGradleAtLeast("7.4")
                       ? "testSources.from(file('python/test'))"
                       : "testSourceDirs += file('python/test')";

    importing.importProject(importing.script(it -> it
      .withIdeaPlugin()
      .addPostfix(
        """
          idea {
            module {
              sourceDirs += file('python/src')
              resourceDirs += file('python/resources')
              %s
            }
          }
          """.formatted(testRoots)
      )
    ));

    importing.assertModules("project");
    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertSourceRoots("project", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("python/src"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("python/resources"))
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("python/test"))
    );
  }

  @Test
  public void testResourceFoldersWithIdeaPlugin() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createProjectSubDirs("src/main/java",
                         "src/main/src2",
                         "src/main/resources",
                         "src/main/resources2",
                         "src/test/java",
                         "src/test/src2",
                         "src/test/resources",
                         "src/test/resources2");

    String testRoots = importing.isGradleAtLeast("7.4")
                       ? """
                            testSources.from(file('src/test/src2'))
                            testResources.from(file('src/test/resources2'))
                         """
                       : """
                            testSourceDirs += file('src/test/src2')
                            testResourceDirs += file('src/test/resources2')
                         """;

    importing.importProject(
      """
        apply plugin: 'java'
        apply plugin: 'idea'
        idea {
          module {
            sourceDirs += file('src/main/src2')
            resourceDirs += file('src/main/resources2')
            %s
          }
        }""".formatted(testRoots)
    );

    importing.assertModules("project", "project.main", "project.test");

    importing.assertExcludes("project", ".gradle", "build");

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertNoSourceRoots("project");

    importing.assertContentRoots("project.main", importing.path("src/main"));
    importing.assertSourceRoots("project.main", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"), importing.path("src/main/src2"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"), importing.path("src/main/resources2"))
    );

    importing.assertContentRoots("project.test", importing.path("src/test"));
    importing.assertSourceRoots("project.test", it -> it
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"), importing.path("src/test/src2"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"), importing.path("src/test/resources2"))
    );


    importing.getCurrentExternalProjectSettings().setResolveModulePerSourceSet(false);
    importing.importProject();

    importing.assertModules("project");

    importing.assertExcludes("project", ".gradle", "build");

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertSourceRoots("project", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"), importing.path("src/main/src2"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"), importing.path("src/main/resources2"))
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"), importing.path("src/test/src2"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"), importing.path("src/test/resources2"))
    );
  }

  @Test
  public void testSourceFoldersTypeAfterReimport() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createProjectSubDirs("src/main/java",
                         "src/main/resources",
                         "src/test/java",
                         "src/test/src2",
                         "src/test/resources",
                         "src/test/resources2",
                         "src/customSourceSet/java",
                         "src/customSourceSet/resources");

    String roots = importing.isGradleAtLeast("7.4")
                   ? """
                       testSources.from(file('src/test/src2'))
                       testResources.from(file('src/test/resources2'))
                       testSources.from(project.sourceSets.customSourceSet.java.srcDirs)
                       testResources.from(project.sourceSets.customSourceSet.resources.srcDirs)
                     """
                   : """
                       testSourceDirs += file('src/test/src2')
                       testResourceDirs += file('src/test/resources2')
                       testSourceDirs += project.sourceSets.customSourceSet.java.srcDirs
                       testResourceDirs += project.sourceSets.customSourceSet.resources.srcDirs
                     """;

    importing.importProject(
      """
        apply plugin: 'java'
        apply plugin: 'idea'
        sourceSets {
            customSourceSet
        }
        idea {
          module {
          %s
          }
        }""".formatted(roots)
    );

    Runnable check = () -> {
      importing.assertModules("project", "project.main", "project.test", "project.customSourceSet");

      importing.assertExcludes("project", ".gradle", "build");

      importing.assertContentRoots("project", importing.getProjectPath());
      importing.assertNoSourceRoots("project");

      importing.assertContentRoots("project.main", importing.path("src/main"));
      importing.assertSourceRoots("project.main", it -> it
        .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
        .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"))
      );

      importing.assertContentRoots("project.test", importing.path("src/test"));
      importing.assertSourceRoots("project.test", it -> it
        .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"), importing.path("src/test/src2"))
        .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"), importing.path("src/test/resources2"))
      );

      importing.assertContentRoots("project.customSourceSet", importing.path("src/customSourceSet"));
      importing.assertSourceRoots("project.customSourceSet", it -> it
        .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/customSourceSet/java"))
        .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/customSourceSet/resources"))
      );
    };

    check.run();
    markModuleSourceFolders("project.customSourceSet", JavaSourceRootType.SOURCE);
    importing.importProject();
    check.run();
  }

  private void markModuleSourceFolders(@NotNull String moduleName, @NotNull JpsModuleSourceRootType<?> rootType) {
    GradleImportingTestFixture importing = importingFixture.get();
    doWriteAction(() -> {
      Module module = importing.getModule(moduleName);
      final ModifiableRootModel model = ModuleRootManager.getInstance(module).getModifiableModel();
      ContentEntry[] contentEntries = model.getContentEntries();
      for (ContentEntry contentEntry : contentEntries) {
        final SourceFolder[] sourceFolders = contentEntry.getSourceFolders();
        for (SourceFolder sourceFolder : sourceFolders) {
          VirtualFile folderFile = sourceFolder.getFile();
          contentEntry.removeSourceFolder(sourceFolder);
          contentEntry.addSourceFolder(folderFile, rootType);
        }
      }
      model.commit();
    });
  }

  @Test
  public void testProjectWithInheritedOutputDirs() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    createDefaultDirs();
    importing.importProject(
      """
        apply plugin: 'java'
        apply plugin: 'idea'
        idea {
          module {
            inheritOutputDirs = true
          }
        }"""
    );

    importing.assertModules("project", "project.main", "project.test");

    importing.assertExcludes("project", ".gradle", "build");

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertNoSourceRoots("project");

    importing.assertContentRoots("project.main", importing.path("src/main"));
    importing.assertSourceRoots("project.main", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"))
    );

    importing.assertContentRoots("project.test", importing.path("src/test"));
    importing.assertSourceRoots("project.test", it -> it
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"))
    );

    importing.assertModuleInheritedOutput("project");
    importing.assertModuleInheritedOutput("project.main");
    importing.assertModuleInheritedOutput("project.test");


    importing.getCurrentExternalProjectSettings().setResolveModulePerSourceSet(false);
    importing.importProject();

    importing.assertModules("project");

    importing.assertExcludes("project", ".gradle", "build");

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertSourceRoots("project", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"))
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"))
    );

    importing.assertModuleInheritedOutput("project");
  }

  @Test
  public void testSourceFoldersMerge() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    createDefaultDirs();
    importing.createProjectSubFile("src/B.java");
    importing.createProjectSubFile("src/resources/res.properties");
    importing.createProjectSubFile("test/BTest.java");
    importing.createProjectSubFile("test/resources/res_test.properties");

    importing.importProject(
      """
        apply plugin: 'java'
        sourceSets {
          main {
            resources.srcDir 'src/resources'
            java.srcDir 'src'
          }
          test {
            resources.srcDir 'test/resources'
            java.srcDir 'test'
          }
        }"""
    );

    importing.assertModules("project", "project.main", "project.test");

    importing.assertExcludes("project", ".gradle", "build");

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertNoSourceRoots("project");

    importing.assertContentRoots("project.main", importing.path("src"));
    importing.assertSourceRoots("project.main", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src"), importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/resources"), importing.path("src/main/resources"))
    );

    importing.assertContentRoots("project.test", importing.path("test"), importing.path("src/test"));
    importing.assertSourceRoots("project.test", it -> it
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("test"), importing.path("src/test/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("test/resources"), importing.path("src/test/resources"))
    );


    importing.getCurrentExternalProjectSettings().setResolveModulePerSourceSet(false);
    importing.importProject();

    importing.assertModules("project");

    importing.assertExcludes("project", ".gradle", "build");

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertSourceRoots("project", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src"), importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/resources"), importing.path("src/main/resources"))
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("test"), importing.path("src/test/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("test/resources"), importing.path("src/test/resources"))
    );
  }

  @Test
  public void testRootsAreNotCreatedIfFilesAreMissing() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createProjectSubFile("src/main/java/A.java");
    importing.createProjectSubFile("src/test/resources/res.properties");

    importing.getCurrentExternalProjectSettings().setResolveModulePerSourceSet(false);
    importing.importProject(
      """
        apply plugin: 'java'
        apply plugin: 'idea'
        sourceSets.main.java.srcDirs file('src/generated/java')
        idea.module {
          generatedSourceDirs += file('src/generated/java')
        }
        """
    );

    importing.assertModules("project");

    importing.assertExcludes("project", ".gradle", "build");

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertSourceRoots("project", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"))
    );
  }

  @Test
  public void testRootsAreAddedWhenAFolderCreated() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createProjectSubFile("src/main/java/A.java");

    importing.getCurrentExternalProjectSettings().setResolveModulePerSourceSet(false);
    importing.importProject(
      """
        apply plugin: 'java'
        apply plugin: 'idea'
        sourceSets.main.java.srcDirs file('src/generated/java')
        idea.module {
          generatedSourceDirs += file('src/generated/java')
        }
        """
    );

    importing.assertModules("project");
    importing.assertSourceRoots("project", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
    );

    importing.createProjectSubFile("src/test/java/ATest.java");
    waitForModulesUpdate();
    importing.assertSourceRoots("project", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"))
    );

    importing.createProjectSubFile("src/main/resources/res.txt");
    waitForModulesUpdate();
    importing.assertSourceRoots("project", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"))
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"))
    );

    importing.createProjectSubFile("src/generated/java/Generated.java");
    waitForModulesUpdate();
    importing.assertSourceRoots("project", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"))
      .sourceRoots(ExternalSystemSourceType.SOURCE_GENERATED, importing.path("src/generated/java"))
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"))
    );
  }

  @Test
  public void testRootsListenersAreUpdatedWithProjectModel() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createProjectSubFile("src/main/java/A.java");

    importing.getCurrentExternalProjectSettings().setResolveModulePerSourceSet(false);
    importing.importProject("apply plugin: 'java'");

    importing.assertModules("project");
    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertSourceRoots("project", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
    );

    importing.getCurrentExternalProjectSettings().setResolveModulePerSourceSet(false);
    importing.importProject(
      """
        apply plugin: 'java'
        
        sourceSets {
          test {
            java.srcDirs = [file('test-src/java')]
          }
        }
        """);

    importing.assertModules("project");
    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertSourceRoots("project", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
    );

    importing.createProjectSubFile("src/test/java/ATest.java");
    importing.createProjectSubFile("test-src/java/BTest.java");
    waitForModulesUpdate();
    importing.assertSourceRoots("project", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("test-src/java"))
    );
  }


  @Test
  public void testSourceAndResourceFoldersCollision() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createProjectSubFile("src/A.java");
    importing.createProjectSubFile("src/production.properties");
    importing.createProjectSubFile("test/Test.java");
    importing.createProjectSubFile("test/test.properties");

    importing.importProject(
      """
        apply plugin: 'java'
        sourceSets {
          main {
            java {
              srcDir 'src'
            }
            resources {
              srcDir 'src'
            }
          }
          test {
            java {
              srcDir 'test'
            }
            resources {
              srcDir 'test'
            }
          }
        }
        """
    );

    importing.assertModules("project", "project.main", "project.test");

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertNoSourceRoots("project");

    importing.assertContentRoots("project.main", importing.path("src"));
    importing.assertSourceRoots("project.main", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src"))
    );

    importing.assertContentRoots("project.test", importing.path("test"), importing.path("src/test"));
    importing.assertSourceRoots("project.test", it -> it
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("test"))
    );


    importing.getCurrentExternalProjectSettings().setResolveModulePerSourceSet(false);
    importing.importProject();

    importing.assertModules("project");

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertSourceRoots("project", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src"))
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("test"))
    );
  }

  @Test
  public void testModuleGroupingFollowGradleProjectStructure() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    /*
    - Gradle project hierarchy
    project
       \--- project1
              \--- project2
              \--- project3

    - Folder hierarchy
     project
        \--- project1
        |       \--- project2
        \--- project3
                \--- src
                       \--- main
                       \--- test
     */
    importing.createProjectSubFile("settings.gradle"
      , """
                           include (':project1', ':project1:project2', ':project1:project3')
                           project(':project1:project3').projectDir = file('project3')
                           rootProject.name = 'rootName'""");

    importing.createProjectSubFile("build.gradle",
                         """
                           project(':').group = 'my.test.rootProject.group'
                           project(':project1').group = 'my.test.project1.group'
                           project(':project1:project2').group = 'my.test.project2.group'
                           project(':project1:project3').group = 'my.test.project3.group'""");

    importing.createProjectSubFile("project1/build.gradle");
    importing.createProjectSubFile("project1/project2/build.gradle");
    importing.createProjectSubFile("project3/build.gradle", "apply plugin: 'java'");
    importing.createProjectSubFile("project3/src/main/java/AClass.java");
    importing.createProjectSubFile("project3/src/test/java/AClassTest.java");

    importing.importProject();

    importing.assertModules("rootName",
                  "rootName.project1",
                  "rootName.project1.project2",
                  "rootName.project1.project3",
                  "rootName.project1.project3.main",
                  "rootName.project1.project3.test");
    importing.assertContentRoots("rootName.project1.project3",
                       FileUtil.toSystemIndependentName(new File(importing.getProjectPath(), "project3").getAbsolutePath()));


    importing.getCurrentExternalProjectSettings().setUseQualifiedModuleNames(false);
    importing.importProject();

    importing.assertModules("rootName",
                  "project1",
                  "project2",
                  "project3",
                  "project3_main",
                  "project3_test");

    importing.assertContentRoots("project3",
                       FileUtil.toSystemIndependentName(new File(importing.getProjectPath(), "project3").getAbsolutePath()));

    importing.assertModuleGroupPath("rootName", "rootName");
    importing.assertModuleGroupPath("project1", "rootName", "project1");
    importing.assertModuleGroupPath("project2", "rootName", "project1", "project2");
    importing.assertModuleGroupPath("project3", "rootName", "project1", "project3");
  }

  @Test
  public void testSourceFoldersOutOfContentRoot() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createProjectSubFile("src/main/java/A.java", "class A {}");
    importing.createProjectSubFile("../outer1/src/main/java/A.java", "class A {}");
    importing.createProjectSubFile("../outer1/src/main/kotlin/A.kt", "class A {}");
    importing.createProjectSubFile("../outer2/src/main/java/A.java", "class A {}");
    importing.createProjectSubFile("../outer3/A.java", "class A {}");
    importing.createProjectSubFile("build/generated/A.java", "class A {}");
    importing.createProjectSubFile("../outer4/generated/A.java", "class A {}");
    importing.createProjectSubFile("build.gradle", importing.script(it -> it
      .withJavaPlugin()
      .withIdeaPlugin()
      .addPrefix(
        """
          sourceSets {
            generated.java.srcDirs += "${buildDir}/generated"
            generated.java.srcDirs += '../outer4/generated'
            main.java.srcDirs += '../outer1/src/main/java'
            main.java.srcDirs += '../outer1/src/main/kotlin'
            main.java.srcDirs += '../outer2/src/main/java'
            main.java.srcDirs += '../outer3'
          }
          """
      ).addPrefix(
        """
          idea {
            module {
              inheritOutputDirs = true
              generatedSourceDirs += file("${buildDir}/generated")
              generatedSourceDirs += file('../outer4/generated')
            }
          }
          """
      )
    ));

    importing.getCurrentExternalProjectSettings().setResolveModulePerSourceSet(true);
    importing.importProject();

    importing.assertModules("project", "project.main", "project.test", "project.generated");

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertNoSourceRoots("project");

    importing.assertContentRoots("project.main",
                       importing.path("src/main"),
                       importing.path("../outer1/src/main"),
                       importing.path("../outer2/src/main"),
                       importing.path("../outer3")
    );
    importing.assertSourceRoots("project.main", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE,
                   importing.path("src/main/java"),
                   importing.path("../outer1/src/main/java"),
                   importing.path("../outer1/src/main/kotlin"),
                   importing.path("../outer2/src/main/java"),
                   importing.path("../outer3")
      )
    );

    importing.assertContentRoots("project.test", importing.path("src/test"));
    importing.assertNoSourceRoots("project.test");

    importing.assertContentRoots("project.generated",
                       importing.path("src/generated"),
                       importing.path("build/generated"),
                       importing.path("../outer4")
    );
    importing.assertSourceRoots("project.generated", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE_GENERATED,
                   importing.path("build/generated"),
                   importing.path("../outer4/generated")
      )
    );

    importing.getCurrentExternalProjectSettings().setResolveModulePerSourceSet(false);
    importing.importProject();

    importing.assertModules("project");

    importing.assertContentRoots("project",
                       importing.getProjectPath(),
                       importing.path("../outer1/src/main/java"),
                       importing.path("../outer1/src/main/kotlin"),
                       importing.path("../outer2/src/main/java"),
                       importing.path("../outer3"),
                       importing.path("../outer4/generated")
    );
    importing.assertSourceRoots("project", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE,
                   importing.path("src/main/java"),
                   importing.path("../outer1/src/main/java"),
                   importing.path("../outer1/src/main/kotlin"),
                   importing.path("../outer2/src/main/java"),
                   importing.path("../outer3")
      )
      .sourceRoots(ExternalSystemSourceType.SOURCE_GENERATED,
                   importing.path("build/generated"),
                   importing.path("../outer4/generated")
      )
    );
  }

  @Test
  public void testMultipleSourcesConsistencyCompilerOutput() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createProjectSubFile("src/main/java/A.java", "class A {}");
    importing.createProjectSubFile("src/main/kotlin/A.kt", "class A {}");

    importing.getCurrentExternalProjectSettings().setResolveModulePerSourceSet(false);
    importing.importProject(importing.script(it -> it
      .withMavenCentral()
      .withKotlinJvmPlugin()
      .withJavaLibraryPlugin()
    ));

    importing.assertModules("project");

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertSourceRoots("project", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"), importing.path("src/main/kotlin"))
    );

    importing.assertModuleOutput("project", importing.getProjectPath() + "/build/classes/java/main", importing.getProjectPath() + "/build/classes/java/test");
  }

  @Test
  public void testExcludedFoldersWithIdeaPlugin() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createProjectSubDirs("submodule");
    importing.importProject(
      """
        apply plugin: 'idea'
        idea {
          module {
            excludeDirs += file('submodule')
          }
        }
        """
    );

    importing.assertModules("project");
    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertExcludes("project", ".gradle", "build", "submodule");

    importing.importProject(
      "apply plugin: 'idea'\n"
    );

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertExcludes("project", ".gradle", "build");
  }

  @Test
  public void testSharedSourceFolders() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createProjectSubFile("settings.gradle", "include 'app1', 'app2'");
    importing.createProjectSubFile("shared/resources/resource.txt");
    importing.createProjectSubFile("app1/build.gradle", importing.script(it -> it
      .withJavaPlugin()
      .addPostfix(
        """
          sourceSets {
            main.resources.srcDir '../shared/resources'
          }
          """
      )
    ));
    importing.createProjectSubFile("app2/build.gradle", importing.script(it -> it
      .withJavaPlugin()
      .addPostfix(
        """
          sourceSets {
            main.resources.srcDir '../shared/resources'
          }
          """
      )
    ));

    importing.getCurrentExternalProjectSettings().setResolveModulePerSourceSet(false);
    importing.importProject();

    importing.assertModules("project", "project.app1", "project.app2");

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertNoSourceRoots("project");

    importing.assertContentRoots("project.app1", importing.path("app1"), importing.path("shared/resources"));
    importing.assertSourceRoots("project.app1", it -> it
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("shared/resources"))
    );

    if (isSharedSourceSupportEnabled(importing.getProject())) {
      importing.assertContentRoots("project.app2", importing.path("app2"), importing.path("shared/resources"));
      importing.assertSourceRoots("project.app2", it -> it
        .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("shared/resources")));
    }
    else {
      importing.assertContentRoots("project.app2", importing.path("app2"));
      importing.assertNoSourceRoots("project.app2");
    }
  }

  @Test
  public void testBuildFileAtSourceRootLayout() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createProjectSubDir("build");
    importing.createProjectSubFile("build.gradle", importing.script(it -> it
      .withJavaPlugin()
      .addPostfix(
        """
          sourceSets {
            main.java.srcDirs = ['.']
          }
          """
      )
    ));

    importing.setRegistryPropertyForTest(GradleExcludeBuildFilesDataService.REGISTRY_KEY, "false");
    importing.getCurrentExternalProjectSettings().setResolveModulePerSourceSet(true);
    importing.importProject();
    importing.assertModules("project", "project.main", "project.test");
    importing.assertContentRoots("project");
    importing.assertContentRoots("project.main", importing.getProjectPath());
    importing.assertExcludes("project.main", "build");
    importing.assertNoExcludePatterns("project.main", importing.getExternalSystemConfigFileName());

    importing.setRegistryPropertyForTest(GradleExcludeBuildFilesDataService.REGISTRY_KEY, "true");
    importing.getCurrentExternalProjectSettings().setResolveModulePerSourceSet(true);
    importing.importProject();
    importing.assertModules("project", "project.main", "project.test");
    importing.assertContentRoots("project");
    importing.assertContentRoots("project.main", importing.getProjectPath());
    importing.assertExcludes("project.main", "build");
    importing.assertExcludePatterns("project.main", importing.getExternalSystemConfigFileName());

    importing.getCurrentExternalProjectSettings().setResolveModulePerSourceSet(false);
    importing.importProject();
    importing.assertModules("project");
    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertExcludes("project", "build");
    importing.assertExcludePatterns("project", importing.getExternalSystemConfigFileName());
  }

  @Test
  @TargetVersions("7.4+")
  public void testJvmTestSuitesImportedInDelegatedMode() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.getCurrentExternalProjectSettings().setDelegatedBuild(true);

    importing.createProjectSubDir("src/main/java");
    importing.createProjectSubDir("src/main/resources");
    importing.createProjectSubDir("src/test/java");
    importing.createProjectSubDir("src/test/resources");
    importing.createProjectSubDir("src/integrationTest/java");
    importing.createProjectSubDir("src/integrationTest/resources");

    importing.importProject(importing.script(it -> it
      .withJavaPlugin()
      .withPlugin("jvm-test-suite")
      .addPostfix(
        """
          testing {
              suites {
                  integrationTest(JvmTestSuite) {}
              }
          }
          """
      )
    ));

    importing.assertModules("project", "project.main", "project.test", "project.integrationTest");

    importing.assertExcludes("project", ".gradle", "build");

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertNoSourceRoots("project");

    importing.assertContentRoots("project.main", importing.path("src/main"));
    importing.assertSourceRoots("project.main", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"))
    );
    importing.assertModuleOutput("project.main", importing.path("build/classes/java/main"), "");
    importing.assertModuleOutputs("project.main", importing.path("build/classes/java/main"), importing.path("build/resources/main"));

    importing.assertContentRoots("project.test", importing.path("src/test"));
    importing.assertSourceRoots("project.test", it -> it
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"))
    );
    importing.assertModuleOutput("project.test", "", importing.path("build/classes/java/test"));
    importing.assertModuleOutputs("project.test", importing.path("build/classes/java/test"), importing.path("build/resources/test"));

    importing.assertContentRoots("project.integrationTest", importing.path("src/integrationTest"));
    importing.assertSourceRoots("project.integrationTest", it -> it
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/integrationTest/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/integrationTest/resources"))
    );
    importing.assertModuleOutput("project.integrationTest", "", importing.path("build/classes/java/integrationTest"));
    importing.assertModuleOutputs("project.integrationTest", importing.path("build/classes/java/integrationTest"), importing.path("build/resources/integrationTest"));
  }

  @Test
  @TargetVersions("7.4+")
  public void testJvmTestSuitesImportedInNonDelegatedMode() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.getCurrentExternalProjectSettings().setDelegatedBuild(false);

    importing.createProjectSubDir("src/main/java");
    importing.createProjectSubDir("src/main/resources");
    importing.createProjectSubDir("src/test/java");
    importing.createProjectSubDir("src/test/resources");
    importing.createProjectSubDir("src/integrationTest/java");
    importing.createProjectSubDir("src/integrationTest/resources");

    importing.importProject(importing.script(it -> it
      .withJavaPlugin()
      .withPlugin("jvm-test-suite")
      .addPostfix(
        """
          testing {
              suites {
                  integrationTest(JvmTestSuite) {}
              }
          }
          """
      )
    ));

    importing.assertModules("project", "project.main", "project.test", "project.integrationTest");

    importing.assertExcludes("project", ".gradle", "build", "out");

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertNoSourceRoots("project");

    importing.assertContentRoots("project.main", importing.path("src/main"));
    importing.assertSourceRoots("project.main", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"))
    );
    importing.assertModuleOutput("project.main", importing.path("out/production/classes"), "");
    importing.assertModuleOutputs("project.main", importing.path("out/production/classes"), importing.path("out/production/resources"));

    importing.assertContentRoots("project.test", importing.path("src/test"));
    importing.assertSourceRoots("project.test", it -> it
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"))
    );
    importing.assertModuleOutput("project.test", "", importing.path("out/test/classes"));
    importing.assertModuleOutputs("project.test", importing.path("out/test/classes"), importing.path("out/test/resources"));

    importing.assertContentRoots("project.integrationTest", importing.path("src/integrationTest"));
    importing.assertSourceRoots("project.integrationTest", it -> it
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/integrationTest/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/integrationTest/resources"))
    );
    importing.assertModuleOutput("project.integrationTest", "", importing.path("out/integrationTest/classes"));
    importing.assertModuleOutputs("project.integrationTest", importing.path("out/integrationTest/classes"), importing.path("out/integrationTest/resources"));
  }

  @Test
  public void testJvmTestFixturesImportedInDelegatedMode() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.getCurrentExternalProjectSettings().setDelegatedBuild(true);

    importing.createProjectSubDir("src/main/java");
    importing.createProjectSubDir("src/main/resources");
    importing.createProjectSubDir("src/test/java");
    importing.createProjectSubDir("src/test/resources");
    importing.createProjectSubDir("src/testFixtures/java");
    importing.createProjectSubDir("src/testFixtures/resources");

    importing.importProject(importing.script(it -> it
      .withJavaPlugin()
      .withPlugin("java-test-fixtures")
    ));

    importing.assertModules("project", "project.main", "project.test", "project.testFixtures");

    importing.assertExcludes("project", ".gradle", "build");

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertNoSourceRoots("project");

    importing.assertContentRoots("project.main", importing.path("src/main"));
    importing.assertSourceRoots("project.main", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"))
    );
    importing.assertModuleOutput("project.main", importing.path("build/classes/java/main"), "");
    importing.assertModuleOutputs("project.main", importing.path("build/classes/java/main"), importing.path("build/resources/main"));

    importing.assertContentRoots("project.test", importing.path("src/test"));
    importing.assertSourceRoots("project.test", it -> it
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"))
    );
    importing.assertModuleOutput("project.test", "", importing.path("build/classes/java/test"));
    importing.assertModuleOutputs("project.test", importing.path("build/classes/java/test"), importing.path("build/resources/test"));

    importing.assertContentRoots("project.testFixtures", importing.path("src/testFixtures"));
    importing.assertSourceRoots("project.testFixtures", it -> it
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/testFixtures/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/testFixtures/resources"))
    );
    importing.assertModuleOutput("project.testFixtures", "", importing.path("build/classes/java/testFixtures"));
    importing.assertModuleOutputs("project.testFixtures", importing.path("build/classes/java/testFixtures"), importing.path("build/resources/testFixtures"));
  }

  @Test
  public void testJvmTestFixturesImportedInNonDelegatedMode() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.getCurrentExternalProjectSettings().setDelegatedBuild(false);

    importing.createProjectSubDir("src/main/java");
    importing.createProjectSubDir("src/main/resources");
    importing.createProjectSubDir("src/test/java");
    importing.createProjectSubDir("src/test/resources");
    importing.createProjectSubDir("src/testFixtures/java");
    importing.createProjectSubDir("src/testFixtures/resources");

    importing.importProject(importing.script(it -> it
      .withJavaPlugin()
      .withPlugin("java-test-fixtures")
    ));

    importing.assertModules("project", "project.main", "project.test", "project.testFixtures");

    importing.assertExcludes("project", ".gradle", "build", "out");

    importing.assertContentRoots("project", importing.getProjectPath());
    importing.assertNoSourceRoots("project");

    importing.assertContentRoots("project.main", importing.path("src/main"));
    importing.assertSourceRoots("project.main", it -> it
      .sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
      .sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"))
    );
    importing.assertModuleOutput("project.main", importing.path("out/production/classes"), "");
    importing.assertModuleOutputs("project.main", importing.path("out/production/classes"), importing.path("out/production/resources"));

    importing.assertContentRoots("project.test", importing.path("src/test"));
    importing.assertSourceRoots("project.test", it -> it
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"))
    );
    importing.assertModuleOutput("project.test", "", importing.path("out/test/classes"));
    importing.assertModuleOutputs("project.test", importing.path("out/test/classes"), importing.path("out/test/resources"));

    importing.assertContentRoots("project.testFixtures", importing.path("src/testFixtures"));
    importing.assertSourceRoots("project.testFixtures", it -> it
      .sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/testFixtures/java"))
      .sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/testFixtures/resources"))
    );
    importing.assertModuleOutput("project.testFixtures", "", importing.path("out/testFixtures/classes"));
    importing.assertModuleOutputs("project.testFixtures", importing.path("out/testFixtures/classes"), importing.path("out/testFixtures/resources"));
  }

  private void createDefaultDirs() throws IOException {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createProjectSubFile("src/main/java/A.java");
    importing.createProjectSubFile("src/test/java/A.java");
    importing.createProjectSubFile("src/main/resources/resource.properties");
    importing.createProjectSubFile("src/test/resources/test_resource.properties");
  }

  protected void waitForModulesUpdate() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      ((SourceFolderManagerImpl)SourceFolderManager.getInstance(importing.getProject())).consumeBulkOperationsState(future -> {
        PlatformTestUtil.waitForFuture(future, 1000);
        return null;
      });
    });
  }
}
