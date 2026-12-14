// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing

import com.intellij.compiler.CompilerConfiguration
import com.intellij.compiler.CompilerConfigurationImpl
import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.util.Computable
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.workspaceModel.ide.legacyBridge.impl.java.JAVA_MODULE_ENTITY_TYPE_ID_NAME
import org.assertj.core.api.BDDAssertions.then
import org.jetbrains.plugins.gradle.GradleManager
import org.jetbrains.plugins.gradle.settings.GradleSettings
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class AnnotationProcessorConfigImportingTest(gradleVersion: String) {

  private val importing by gradleImportingFixture(gradleVersion)

  @Test
  fun `test annotation processor config imported in module per project mode`() {
    importing.currentExternalProjectSettings.isResolveModulePerSourceSet = false

    importing.importProject {
      withJavaPlugin()
      withMavenCentral()
      addDependency("compileOnly", "org.projectlombok:lombok:1.18.8")
      addDependency("annotationProcessor", "org.projectlombok:lombok:1.18.8")
    }

    val config = CompilerConfiguration.getInstance(importing.project) as CompilerConfigurationImpl
    val moduleProcessorProfiles = config.moduleProcessorProfiles

    then(moduleProcessorProfiles)
      .describedAs("An annotation processor profile should be created for Gradle module")
      .hasSize(1)

    with (moduleProcessorProfiles[0]) {
      then(isEnabled).isTrue()
      then(isObtainProcessorsFromClasspath).isFalse()
      then(processorPath).contains("lombok")
      then(moduleNames).containsExactly("project")
    }

    importing.importProject()

    val moduleProcessorProfilesAfterReImport = config.moduleProcessorProfiles
    then(moduleProcessorProfilesAfterReImport)
      .describedAs("Duplicate annotation processor profile should not appear")
      .hasSize(1)
  }

  @Test
  fun `test annotation processor modification in module per project mode`() {
    importing.currentExternalProjectSettings.isResolveModulePerSourceSet = false

    importing.importProject {
      withJavaPlugin()
      withMavenCentral()
      addDependency("compileOnly", "org.projectlombok:lombok:1.18.8")
      addDependency("annotationProcessor", "org.projectlombok:lombok:1.18.8")
    }

    val config = CompilerConfiguration.getInstance(importing.project) as CompilerConfigurationImpl
    val moduleProcessorProfiles = config.moduleProcessorProfiles

    then(moduleProcessorProfiles)
      .describedAs("An annotation processor profile should be created for Gradle module")
      .hasSize(1)

    importing.importProject {
      withJavaPlugin()
      withMavenCentral()
      addDependency("compileOnly", "com.google.dagger:dagger:2.24")
      addDependency("annotationProcessor", "com.google.dagger:dagger-compiler:2.24")
    }

    val modifiedProfiles = config.moduleProcessorProfiles

    then(modifiedProfiles)
      .describedAs("An annotation processor should be updated, not added")
      .hasSize(1)

    with (modifiedProfiles[0]) {
      then(isEnabled).isTrue()
      then(isObtainProcessorsFromClasspath).isFalse()
      then(processorPath)
        .describedAs("annotation processor config path should point to new annotation processor")
        .contains("dagger")
      then(moduleNames).containsExactly("project")
    }
  }

  @Test
  fun `test annotation processor config imported in modules per source set mode`() {
    importing.importProject {
      withJavaPlugin()
      withMavenCentral()
      addDependency("compileOnly", "org.projectlombok:lombok:1.18.8")
      addDependency("annotationProcessor", "org.projectlombok:lombok:1.18.8")
    }

    val config = CompilerConfiguration.getInstance(importing.project) as CompilerConfigurationImpl
    val moduleProcessorProfiles = config.moduleProcessorProfiles

    then(moduleProcessorProfiles)
      .describedAs("An annotation processor profile should be created for Gradle module")
      .hasSize(1)

    with (moduleProcessorProfiles[0]) {
      then(isEnabled).isTrue()
      then(isObtainProcessorsFromClasspath).isFalse()
      then(processorPath).contains("lombok")
      then(moduleNames).containsExactly("project.main")
    }
  }

  @Test
  fun `test annotation processor config imported correctly for multimodule project`() {

    importing.createProjectSubFile("settings.gradle", importing.including("projectA", "projectB"))

    importing.importProject {
      allprojects {
        withMavenCentral()
        withJavaPlugin()
        addDependency("compileOnly", "org.projectlombok:lombok:1.18.8")
        addDependency("annotationProcessor", "org.projectlombok:lombok:1.18.8")
      }
    }

    val config = CompilerConfiguration.getInstance(importing.project) as CompilerConfigurationImpl
    val moduleProcessorProfiles = config.moduleProcessorProfiles

    then(moduleProcessorProfiles)
      .describedAs("An annotation processor profile should be created for Gradle module")
      .hasSize(1)

    with (moduleProcessorProfiles[0]) {
      then(isEnabled).isTrue()
      then(isObtainProcessorsFromClasspath).isFalse()
      then(processorPath).contains("lombok")
      then(moduleNames).contains("project.main", "project.projectA.main", "project.projectB.main")
    }
  }

  @Test
  fun `test annotation processor output folders imported properly`() {

    // default location for processor output when building by IDEA
    val ideaGeneratedDir = "src/main/generated"
    importing.createProjectSubFile("$ideaGeneratedDir/Generated.java",
                         "public class Generated {}")
    // default location for processor output when building by Gradle
    val gradleGeneratedDir = "build/generated/sources/annotationProcessor/java/main"
    importing.createProjectSubFile("$gradleGeneratedDir/Generated.java",
                         "public class Generated {}")

    importing.createBuildFile {
      withJavaPlugin()
      withMavenCentral()
      addDependency("annotationProcessor", "org.projectlombok:lombok:1.18.8")
    }

    // import with default settings: delegate build to gradle
    importing.importProject()

    importing.assertSourceRoots("project.main") {
      it.sourceRoots(ExternalSystemSourceType.SOURCE_GENERATED, importing.path(gradleGeneratedDir))
    }

    importing.currentExternalProjectSettings.delegatedBuild = false

    // import with build by intellij idea
    importing.importProject()
    importing.assertSourceRoots("project.main") {
      it.sourceRoots(ExternalSystemSourceType.SOURCE_GENERATED, importing.path(ideaGeneratedDir))
    }

    // subscribe to build delegation changes in current project
    (ExternalSystemApiUtil.getManager(GradleConstants.SYSTEM_ID) as GradleManager).runActivity(importing.project)
    // switch delegation to gradle
    importing.currentExternalProjectSettings.delegatedBuild = true
    GradleSettings.getInstance(importing.project).publisher.onBuildDelegationChange(true, importing.projectPath)
    importing.assertSourceRoots("project.main") {
      it.sourceRoots(ExternalSystemSourceType.SOURCE_GENERATED, importing.path(gradleGeneratedDir))
    }

    // switch delegation to idea
    importing.currentExternalProjectSettings.delegatedBuild = false
    GradleSettings.getInstance(importing.project).publisher.onBuildDelegationChange(false, importing.projectPath)
    importing.assertSourceRoots("project.main") {
      it.sourceRoots(ExternalSystemSourceType.SOURCE_GENERATED, importing.path(ideaGeneratedDir))
    }
  }

  @Test
  fun `test two different annotation processors`() {
    importing.createProjectSubFile("settings.gradle", importing.including("project1", "project2"))

    importing.importProject {
      allprojects {
        withMavenCentral()
        withJavaPlugin()
      }
      project("project1") {
        addDependency("compileOnly", "org.projectlombok:lombok:1.18.8")
        addDependency("annotationProcessor", "org.projectlombok:lombok:1.18.8")
      }
      project("project2") {
        addDependency("compileOnly", "com.google.dagger:dagger:2.24")
        addDependency("annotationProcessor", "com.google.dagger:dagger-compiler:2.24")
      }
    }

    val config = CompilerConfiguration.getInstance(importing.project) as CompilerConfigurationImpl
    val moduleProcessorProfiles = config.moduleProcessorProfiles

    then(moduleProcessorProfiles)
      .describedAs("Annotation processors profiles should be created correctly")
      .hasSize(2)
      .anyMatch {
        it.isEnabled && !it.isObtainProcessorsFromClasspath
        && it.processorPath.contains("lombok")
        && it.moduleNames == setOf("project.project1.main")
      }
      .anyMatch {
        it.isEnabled && !it.isObtainProcessorsFromClasspath
        && it.processorPath.contains("dagger")
        && it.moduleNames == setOf("project.project2.main")
      }
  }

  @Test
   fun `test change modules included in processor profile`() {
    importing.createProjectSubFile("settings.gradle", importing.including("project1", "project2"))
    importing.importProject {
      allprojects {
        withMavenCentral()
        withJavaPlugin()
      }
      project("project1") {
        addDependency("compileOnly", "org.projectlombok:lombok:1.18.8")
        addDependency("annotationProcessor", "org.projectlombok:lombok:1.18.8")
      }
    }

    then((CompilerConfiguration.getInstance(importing.project) as CompilerConfigurationImpl)
           .moduleProcessorProfiles)
      .describedAs("Annotation processor profile includes wrong module")
      .extracting("moduleNames")
      .containsExactly(setOf("project.project1.main"))

    importing.importProject {
      allprojects {
        withMavenCentral()
        withJavaPlugin()
      }
      project("project2") {
        addDependency("compileOnly", "org.projectlombok:lombok:1.18.8")
        addDependency("annotationProcessor", "org.projectlombok:lombok:1.18.8")
      }
    }

    then((CompilerConfiguration.getInstance(importing.project) as CompilerConfigurationImpl)
           .moduleProcessorProfiles)
         .describedAs("Annotation processor profile includes wrong module")
         .extracting("moduleNames")
         .containsExactly(setOf("project.project2.main"))
   }

  @Test
  fun `test annotation processor with transitive deps`() {
    importing.importProject {
      withJavaPlugin()
      withMavenCentral()
      // this is not an annotation processor but has transitive deps
      addDependency("annotationProcessor", "junit:junit:4.12")
    }

    then((CompilerConfiguration.getInstance(importing.project) as CompilerConfigurationImpl)
           .moduleProcessorProfiles[0]
           .processorPath)
      .describedAs("Annotation processor path should include junit and hamcrest")
      .contains("junit", "hamcrest")
  }

  @Test
  @TargetVersions("<=8.1.x")
  fun `test gradle-apt-plugin settings are imported`() {
    importing.importProject {
      withMavenCentral()
      withBuildScriptRepository {
        mavenRepository("https://repo.labs.intellij.net/plugins-gradle-org")
      }
      addBuildScriptClasspath("net.ltgt.gradle:gradle-apt-plugin:0.21")
      applyPlugin("net.ltgt.apt")
      applyPlugin("java")
      addDependency("compileOnly", "org.immutables:value-annotations:2.7.1")
      addDependency("annotationProcessor", "org.immutables:value:2.7.1")
    }

    val config = CompilerConfiguration.getInstance(importing.project) as CompilerConfigurationImpl
    val moduleProcessorProfiles = config.moduleProcessorProfiles

    then(moduleProcessorProfiles)
      .describedAs("An annotation processor profile should be created for Gradle module")
      .hasSize(1)

    with (moduleProcessorProfiles[0]) {
      then(isEnabled).isTrue()
      then(isObtainProcessorsFromClasspath).isFalse()
      then(processorPath).contains("immutables")
      then(moduleNames).containsExactly("project.main")
    }
  }


  @Test
  fun `test custom annotation processor configurations are imported`() {
    importing.importProject {
      withJavaPlugin()
      withMavenCentral()
      addDependency("compileOnly", "org.immutables:value-annotations:2.7.1")
      addDependency("apt", "org.immutables:value:2.7.1")
      addPrefix("""      
        |configurations {
        |  apt
        |}
        |compileJava {
        |  options.annotationProcessorPath = configurations.apt
        |}
      """.trimMargin())
    }

    val config = CompilerConfiguration.getInstance(importing.project) as CompilerConfigurationImpl
    val moduleProcessorProfiles = config.moduleProcessorProfiles

    then(moduleProcessorProfiles)
      .describedAs("An annotation processor profile should be created for Gradle module")
      .hasSize(1)

    with (moduleProcessorProfiles[0]) {
      then(isEnabled).isTrue()
      then(isObtainProcessorsFromClasspath).isFalse()
      then(processorPath).contains("immutables")
      then(moduleNames).containsExactly("project.main")
    }
  }

  @Test
  fun `test annotation processor profiles of non gradle projects are not removed`() {
    val nonGradleModule = runInEdtAndGet {
      ApplicationManager.getApplication().runWriteAction(Computable {
        ModuleManager.getInstance(importing.project).newModule(importing.project.basePath!! + "/java_module", JAVA_MODULE_ENTITY_TYPE_ID_NAME)
      })
    }

    val config = CompilerConfiguration.getInstance(importing.project) as CompilerConfigurationImpl
    config.addNewProcessorProfile("other").addModuleName(nonGradleModule.name)

    importing.importProject {
      withJavaLibraryPlugin()
      addCompileOnlyDependency("org.projectlombok:lombok:1.18.8")
      addDependency("annotationProcessor", "org.projectlombok:lombok:1.18.8")
    }

    val annotationProcessingConfiguration = config.getAnnotationProcessingConfiguration(nonGradleModule)

    then(annotationProcessingConfiguration.name)
      .isEqualTo("other")
  }

  @Test
  fun `test annotation processor generated sources for java-test-fixtures`() {
    val annotationProcessor = "build/generated/sources/annotationProcessor"

    importing.createProjectSubDir("src/main/java")
    importing.createProjectSubDir("src/main/resources")
    importing.createProjectSubDir("src/test/java")
    importing.createProjectSubDir("src/test/resources")
    importing.createProjectSubDir("src/testFixtures/java")
    importing.createProjectSubDir("src/testFixtures/resources")
    importing.createProjectSubDir("$annotationProcessor/java/main")
    importing.createProjectSubDir("$annotationProcessor/java/test")
    importing.createProjectSubDir("$annotationProcessor/java/testFixtures")

    importing.importProject {
      withJavaPlugin()
      withMavenCentral()
      withPlugin("java-test-fixtures")
      addDependency("annotationProcessor", "org.projectlombok:lombok:1.18.8")
      addDependency("testAnnotationProcessor", "org.projectlombok:lombok:1.18.8")
      addDependency("testFixturesAnnotationProcessor", "org.projectlombok:lombok:1.18.8")
    }

    importing.assertModules("project", "project.main", "project.test", "project.testFixtures")

    importing.assertContentRoots("project", importing.projectPath)
    importing.assertNoSourceRoots("project")

    importing.assertContentRoots("project.main", importing.path("src/main"), importing.path("$annotationProcessor/java/main"))
    importing.assertSourceRoots("project.main") {
      it.sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
      it.sourceRoots(ExternalSystemSourceType.SOURCE_GENERATED, importing.path("$annotationProcessor/java/main"))
      it.sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"))
    }

    importing.assertContentRoots("project.test", importing.path("src/test"), importing.path("$annotationProcessor/java/test"))
    importing.assertSourceRoots("project.test") {
      it.sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"))
      it.sourceRoots(ExternalSystemSourceType.TEST_GENERATED, importing.path("$annotationProcessor/java/test"))
      it.sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"))
    }

    importing.assertContentRoots("project.testFixtures", importing.path("src/testFixtures"), importing.path("$annotationProcessor/java/testFixtures"))
    importing.assertSourceRoots("project.testFixtures") {
      it.sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/testFixtures/java"))
      it.sourceRoots(ExternalSystemSourceType.TEST_GENERATED, importing.path("$annotationProcessor/java/testFixtures"))
      it.sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/testFixtures/resources"))
    }
  }

  @Test
  @TargetVersions("7.4+")
  fun `test annotation processor generated sources for jvm-test-suite`() {
    val annotationProcessor = "build/generated/sources/annotationProcessor"

    importing.createProjectSubDir("src/main/java")
    importing.createProjectSubDir("src/main/resources")
    importing.createProjectSubDir("src/test/java")
    importing.createProjectSubDir("src/test/resources")
    importing.createProjectSubDir("src/integrationTest/java")
    importing.createProjectSubDir("src/integrationTest/resources")
    importing.createProjectSubDir("$annotationProcessor/java/main")
    importing.createProjectSubDir("$annotationProcessor/java/test")
    importing.createProjectSubDir("$annotationProcessor/java/integrationTest")

    importing.importProject {
      withJavaPlugin()
      withMavenCentral()
      withPlugin("jvm-test-suite")
      addDependency("annotationProcessor", "org.projectlombok:lombok:1.18.8")
      addDependency("testAnnotationProcessor", "org.projectlombok:lombok:1.18.8")
      withPostfix {
        call("testing") {
          call("suites") {
            call("integrationTest", code("JvmTestSuite")) {
              call("dependencies") {
                call("annotationProcessor", "org.projectlombok:lombok:1.18.8")
              }
            }
          }
        }
      }
    }

    importing.assertModules("project", "project.main", "project.test", "project.integrationTest")

    importing.assertContentRoots("project", importing.projectPath)
    importing.assertNoSourceRoots("project")

    importing.assertContentRoots("project.main", importing.path("src/main"), importing.path("$annotationProcessor/java/main"))
    importing.assertSourceRoots("project.main") {
      it.sourceRoots(ExternalSystemSourceType.SOURCE, importing.path("src/main/java"))
      it.sourceRoots(ExternalSystemSourceType.SOURCE_GENERATED, importing.path("$annotationProcessor/java/main"))
      it.sourceRoots(ExternalSystemSourceType.RESOURCE, importing.path("src/main/resources"))
    }

    importing.assertContentRoots("project.test", importing.path("src/test"), importing.path("$annotationProcessor/java/test"))
    importing.assertSourceRoots("project.test") {
      it.sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/test/java"))
      it.sourceRoots(ExternalSystemSourceType.TEST_GENERATED, importing.path("$annotationProcessor/java/test"))
      it.sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/test/resources"))
    }

    importing.assertContentRoots("project.integrationTest", importing.path("src/integrationTest"), importing.path("$annotationProcessor/java/integrationTest"))
    importing.assertSourceRoots("project.integrationTest") {
      it.sourceRoots(ExternalSystemSourceType.TEST, importing.path("src/integrationTest/java"))
      it.sourceRoots(ExternalSystemSourceType.TEST_GENERATED, importing.path("$annotationProcessor/java/integrationTest"))
      it.sourceRoots(ExternalSystemSourceType.TEST_RESOURCE, importing.path("src/integrationTest/resources"))
    }
  }
}