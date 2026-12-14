// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing;

import com.intellij.compiler.CompilerConfiguration;
import com.intellij.compiler.CompilerConfigurationImpl;
import com.intellij.compiler.CompilerWorkspaceConfiguration;
import com.intellij.compiler.impl.javaCompiler.javac.JavacConfiguration;
import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource;
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture;
import com.intellij.openapi.application.ReadAction;
import com.intellij.packaging.artifacts.Artifact;
import com.intellij.packaging.artifacts.ArtifactManager;
import com.intellij.packaging.elements.PackagingElement;
import com.intellij.packaging.impl.elements.ArchivePackagingElement;
import com.intellij.packaging.impl.elements.ArtifactPackagingElement;
import com.intellij.packaging.impl.elements.ModuleOutputPackagingElement;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.jps.model.java.compiler.JpsJavaCompilerOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;

import java.util.List;

import static com.intellij.gradle.testFramework.importing.GradleImportingFixtures.gradleImportingFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.jetbrains.plugins.gradle.importing.GradleSettingsImportingFixtures.gradleSettingsImportingFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Vladislav.Soroka
 */
@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
public class GradleJavaSettingsImportingTest {

  private final TestFixture<GradleImportingTestFixture> importingFixture;
  private final TestFixture<GradleSettingsImportingTestFixture> settingsFixture;

  public GradleJavaSettingsImportingTest(String gradleVersion) {
    importingFixture = gradleImportingFixture(gradleVersion, GradleSettingsImportingTestFixture.IMPORTING_OPTIONS);
    settingsFixture = gradleSettingsImportingFixture(importingFixture);
  }

  @Test
  public void testCompilerConfigurationSettingsImport() throws Exception {

    importingFixture.get().importProject(
      settingsFixture.get().withGradleIdeaExtPlugin(
        """
          idea {
            project.settings {
              compiler {
                resourcePatterns = '!*.java;!*.class'
                clearOutputDirectory = false
                addNotNullAssertions = false
                autoShowFirstErrorInEditor = false
                displayNotificationPopup = false
                enableAutomake = false
                parallelCompilation = true
                rebuildModuleOnDependencyChange = false
                javac {
                  preferTargetJDKCompiler = false
                  javacAdditionalOptions = '-Dkey=val'
                  generateNoWarnings = true
                }
              }
            }
          }""")
    );

    final CompilerConfigurationImpl compilerConfiguration =
      (CompilerConfigurationImpl)CompilerConfiguration.getInstance(importingFixture.get().getProject());
    final CompilerWorkspaceConfiguration workspaceConfiguration = CompilerWorkspaceConfiguration.getInstance(importingFixture.get().getProject());

    assertThat(compilerConfiguration.getResourceFilePatterns()).containsExactlyInAnyOrder("!*.class", "!*.java");
    assertFalse(workspaceConfiguration.CLEAR_OUTPUT_DIRECTORY);
    assertFalse(compilerConfiguration.isAddNotNullAssertions());
    assertFalse(workspaceConfiguration.AUTO_SHOW_ERRORS_IN_EDITOR);
    assertFalse(workspaceConfiguration.DISPLAY_NOTIFICATION_POPUP);
    assertFalse(workspaceConfiguration.MAKE_PROJECT_ON_SAVE);
    assertTrue(compilerConfiguration.isParallelCompilationEnabled());
    assertFalse(workspaceConfiguration.REBUILD_ON_DEPENDENCY_CHANGE);

    final JpsJavaCompilerOptions javacOpts = JavacConfiguration.getOptions(importingFixture.get().getProject(), JavacConfiguration.class);
    assertFalse(javacOpts.PREFER_TARGET_JDK_COMPILER);
    assertEquals("-Dkey=val", javacOpts.ADDITIONAL_OPTIONS_STRING);
    assertTrue(javacOpts.GENERATE_NO_WARNINGS);
  }

  @Test
  public void testArtifactsSettingsImport() throws Exception {
    importingFixture.get().importProject(
      settingsFixture.get().withGradleIdeaExtPlugin(
        """
          import org.jetbrains.gradle.ext.*
          idea {
            project.settings {
              ideArtifacts {
                myArt {
                   file("build.gradle")
                }
              }
            }
          }"""
      )
    );
    importingFixture.get().importProject();
    ArtifactManager artifactManager = ArtifactManager.getInstance(importingFixture.get().getProject());
    Artifact artifact = ReadAction.compute(() -> artifactManager.getArtifacts()[0]);
    assertEquals("myArt", artifact.getName());
  }


  @Test
  public void testArtifactsReferenceImport() throws Exception {
    importingFixture.get().importProject(
      importingFixture.get().createBuildScriptBuilder()
        .withGradleIdeaExtPlugin()
        .addPostfix(
          "idea.project.settings {",
          "  ideArtifacts {",
          "    SomeArt {",
          "      archive(\"main.jar\") {",
          "        moduleOutput(idea.module.name)",
          "      }",
          "    }",
          "    ArtifactRef {",
          "      artifact('SomeArt')",
          "    }",
          "  }",
          "}"
        )
        .generate()
    );


    ArtifactManager artifactsManager = ArtifactManager.getInstance(importingFixture.get().getProject());
    Artifact artifact = ReadAction.compute(() -> artifactsManager.findArtifact("ArtifactRef"));
    assertNotNull(artifact);
    List<PackagingElement<?>> children = artifact.getRootElement().getChildren();
    assertEquals(1, children.size());
    PackagingElement<?> element = children.get(0);
    assertInstanceOf(ArtifactPackagingElement.class, element);
    assertEquals("SomeArt", ((ArtifactPackagingElement)element).getArtifactName());
  }

  @Test
  public void testModuleReferenceImport() throws Exception {
    importingFixture.get().importProject(
      importingFixture.get().createBuildScriptBuilder()
        .withGradleIdeaExtPlugin()
        .addPostfix(
          "idea.project.settings {",
          "  ideArtifacts {",
          "    SomeArt {",
          "      archive(\"main.jar\") {",
          "        moduleOutput(idea.module.name)",
          "        moduleOutput(\"unknown_module\")",
          "      }",
          "    }",
          "  }",
          "}"
        )
        .generate()
    );


    ArtifactManager artifactsManager = ArtifactManager.getInstance(importingFixture.get().getProject());
    Artifact artifact = ReadAction.compute(() -> artifactsManager.findArtifact("SomeArt"));
    assertNotNull(artifact);
    List<PackagingElement<?>> artifactChildren = artifact.getRootElement().getChildren();
    assertEquals(1, artifactChildren.size());
    PackagingElement<?> archive = artifactChildren.get(0);
    assertNotNull(archive);
    assertInstanceOf(ArchivePackagingElement.class, archive);
    List<PackagingElement<?>> archiveChildren = ((ArchivePackagingElement)archive).getChildren();
    assertEquals(2, archiveChildren.size());

    PackagingElement<?> moduleOutput1 = archiveChildren.get(0);
    assertInstanceOf(ModuleOutputPackagingElement.class, moduleOutput1);
    assertEquals("project", ((ModuleOutputPackagingElement)moduleOutput1).getModuleName());

    PackagingElement<?> moduleOutput2 = archiveChildren.get(1);
    assertInstanceOf(ModuleOutputPackagingElement.class, moduleOutput2);
    assertEquals("unknown_module", ((ModuleOutputPackagingElement)moduleOutput2).getModuleName());
  }
}
