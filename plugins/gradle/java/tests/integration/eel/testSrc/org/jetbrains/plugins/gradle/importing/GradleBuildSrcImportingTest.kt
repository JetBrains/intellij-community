// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.gradle.service.GradleBuildClasspathManager
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import org.opentest4j.AssertionFailedError
import java.util.function.Consumer

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class GradleBuildSrcImportingTest(gradleVersion: String) {

  private val importing by gradleImportingFixture(gradleVersion)

  @Test
  fun `test buildSrc project is imported as modules`() {
    importing.createProjectSubFile("buildSrc/src/main/java/my/pack/TestPlugin.java",
                         """
                            package my.pack;
                            import org.gradle.api.Project;
                            import org.gradle.api.Plugin;
                            public class TestPlugin implements Plugin<Project> {
                              public void apply(Project project){};
                            }
                            """.trimIndent())
    importing.importProject("apply plugin: 'java'\n" +
                  "apply plugin: my.pack.TestPlugin")
    importing.assertModules("project", "project.main", "project.test",
                  "project.buildSrc", "project.buildSrc.main", "project.buildSrc.test")
    assertBuildScriptClassPathContains("project.main", listSourceFoldersOf("project.buildSrc.main"))
  }

  @Test
  fun `test buildSrc project with custom compiler out and not disabled delegation is imported`() {
    importing.currentExternalProjectSettings.delegatedBuild = false
    importing.createProjectSubFile("buildSrc/build.gradle",
                         """
                           apply plugin: 'idea'

                           idea.module {
                             outputDir = file("build/foo")
                             testOutputDir = file("build/bar")
                           }
                            """.trimIndent())
    importing.importProject("apply plugin: 'java'\n")

    importing.assertModuleOutput("project.buildSrc.main", "${importing.projectPath}/buildSrc/build/foo", "")
    importing.assertModuleOutput("project.buildSrc.test", "", "${importing.projectPath}/buildSrc/build/bar")
  }


  @Test
  fun `test buildSrc project level dependencies are imported`() {
    val dependency = "junit:junit:4.12"
    val dependencyName = "Gradle: junit:junit:4.12"

    importing.createBuildFile("buildSrc") {
      withMavenCentral()
      addTestImplementationDependency(dependency)
    }
    importing.importProject("")
    importing.assertModules("project",
                  "project.buildSrc", "project.buildSrc.main", "project.buildSrc.test")
    val moduleLibDeps = importing.getModuleLibDeps("project.buildSrc.test", dependencyName)
    assertThat(moduleLibDeps).hasSize(1).allSatisfy(Consumer {
      assertThat(it.libraryLevel).isEqualTo("project")
    })
  }

  @Test
  fun `test explore files after double importing`() {
    importing.createProjectSubFile("buildSrc/build.gradle", importing.createBuildScriptBuilder().withJUnit4().generate())
    importing.importProject("")
    importing.importProject("")

    assertDoesNotThrow {
      ModuleManager.getInstance(importing.project).modules.forEach { module ->
        ModuleRootManager.getInstance(module).orderEntries.forEach { entry ->
          entry.getFiles(OrderRootType.SOURCES)
        }
      }
    }
  }

  @TargetVersions("6.7+") // since 6.7 included builds become "visible" for `buildSrc` project https://docs.gradle.org/6.7-rc-1/release-notes.html#build-src
  @Test
  fun `test buildSrc with applied plugins provided by included build of the root project`() {
    importing.createProjectSubFile("buildSrc/build.gradle", "plugins { id 'myproject.my-test-plugin' }\n")
    importing.createProjectSubFile("buildSrc/settings.gradle", "")
    val depJar = importing.createProjectJarSubFile("buildSrc/libs/myLib.jar")
    importing.createProjectSubFile("build-plugins/settings.gradle", "")
    importing.createProjectSubFile("build-plugins/build.gradle", "plugins { id 'groovy-gradle-plugin' }\n")
    importing.createProjectSubFile("build-plugins/src/main/groovy/myproject.my-test-plugin.gradle",
                         "plugins { id 'java' }\n" +
                         "dependencies { implementation files('libs/myLib.jar') }\n")

    importing.createSettingsFile("includeBuild 'build-plugins'")
    importing.importProject("")
    importing.assertModules("project",
                  "project.buildSrc", "project.buildSrc.main", "project.buildSrc.test",
                  "build-plugins", "build-plugins.main", "build-plugins.test")

    importing.assertModuleLibDep("project.buildSrc.main", importing.convertToLibraryName(depJar), depJar.url)
  }

  /**
   * since 6.7 included builds become "visible" for `buildSrc` project https://docs.gradle.org/6.7-rc-1/release-notes.html#build-src
   * !!! Note, this is true only for builds included from the "root" build and it becomes visible also for "nested" `buildSrc` projects !!!
   * Transitive included builds are not visible even for related "transitive" `buildSrc` projects
   * due to limitation caused by specific ordering requirement:  "include order is important if an included build provides a plugin which should be discovered very very early".
   * It can be improved in the future Gradle releases.
   */
  @TargetVersions("6.7+")
  @Test
  fun `test nested buildSrc with applied plugins provided by included build of the root project`() {
    importing.createProjectSubFile("build-plugins/settings.gradle", "")
    importing.createProjectSubFile("build-plugins/build.gradle", "plugins { id 'groovy-gradle-plugin' }\n")
    importing.createProjectSubFile("build-plugins/src/main/groovy/myproject.my-test-plugin.gradle",
                         "plugins { id 'java' }\n" +
                         "dependencies { implementation files('libs/myLib.jar') }\n")

    importing.createProjectSubFile("another-build/settings.gradle", "")
    importing.createProjectSubFile("another-build/buildSrc/build.gradle", "plugins { id 'myproject.my-test-plugin' }\n")
    importing.createProjectSubFile("another-build/buildSrc/settings.gradle", "")
    val depJar = importing.createProjectJarSubFile("another-build/buildSrc/libs/myLib.jar")

    importing.createSettingsFile("includeBuild 'build-plugins'\n" +
                       "includeBuild 'another-build'")

    importing.importProject("")
    importing.assertModules("project",
                  "build-plugins", "build-plugins.main", "build-plugins.test",
                  "another-build", "another-build.buildSrc", "another-build.buildSrc.main", "another-build.buildSrc.test")

    importing.assertModuleLibDep("another-build.buildSrc.main", importing.convertToLibraryName(depJar), depJar.url)
  }


  /**
   * since 6.7 included builds become "visible" for `buildSrc` project https://docs.gradle.org/6.7-rc-1/release-notes.html#build-src
   * !!! Note, this is true only for builds included from the "root" build and it becomes visible also for "nested" `buildSrc` projects !!!
   * Check an edge case of transitive included builds  reaching the buildSrc. Such chain should be ignored, as it may cause failure with Gradle 7.2+
   * Related issue in Gradle's tracker: https://github.com/gradle/gradle/issues/20898
   */
  @TargetVersions("6.7+")
  @Test
  fun `test nested buildSrc with a transitive included builds chain reaching it`() {
    importing.createProjectSubFile("build-plugins/settings.gradle", "")
    importing.createProjectSubFile("build-plugins/build.gradle", "plugins { id 'groovy-gradle-plugin' }\n")
    importing.createProjectSubFile("build-plugins/src/main/groovy/myproject.my-test-plugin.gradle",
                         "plugins { id 'java' }\n" +
                         "dependencies { implementation files('libs/myLib.jar') }\n")

    importing.createProjectSubFile("another-build/settings.gradle", "")
    importing.createProjectSubFile("another-build/buildSrc/build.gradle", "plugins { id 'myproject.my-test-plugin' }\n")
    importing.createProjectSubFile("another-build/buildSrc/settings.gradle", "")
    val depJar = importing.createProjectJarSubFile("another-build/buildSrc/libs/myLib.jar")

    importing.createProjectSubFile("included-build/settings.gradle", "includeBuild '../another-build'")

    importing.createSettingsFile("includeBuild 'build-plugins'\n" +
                       "includeBuild 'included-build'")

    importing.importProject("")
    importing.assertModules("project",
                  "build-plugins", "build-plugins.main", "build-plugins.test",
                  "included-build",
                  "another-build", "another-build.buildSrc", "another-build.buildSrc.main", "another-build.buildSrc.test")

    importing.assertModuleLibDep("another-build.buildSrc.main", importing.convertToLibraryName(depJar), depJar.url)
  }

  @TargetVersions("6.7+")
  @Test
  fun `test buildSrc project dependencies on projects of build included from the main build`() {
    importing.createProjectSubFile("buildSrc/build.gradle", "plugins { id 'java' }\n" +
                                                  "dependencies {\n" +
                                                  "    implementation 'test:greeter'\n" +
                                                  "}")
    importing.createProjectSubFile("buildSrc/settings.gradle", "")
    importing.createProjectSubFile("buildSrc/src/main/java/my/GreetingTask.java", "package my;\n" +
                                                                        "import com.example.greeter.Greeter;\n" +
                                                                        "import org.gradle.api.DefaultTask;\n" +
                                                                        "import org.gradle.api.tasks.TaskAction;\n" +
                                                                        "import org.gradle.api.tasks.Input;\n" +
                                                                        "import org.gradle.api.provider.Property;\n" +
                                                                        "public abstract class GreetingTask extends DefaultTask {\n" +
                                                                        "    @Input\n" +
                                                                        "    public abstract Property<String> getGreeting();\n" +
                                                                        "    @TaskAction\n" +
                                                                        "    public void greet() {\n" +
                                                                        "        Greeter.greet(getGreeting().get());\n" +
                                                                        "    }\n" +
                                                                        "}\n")

    importing.createProjectSubFile("another-build/settings.gradle", "rootProject.name = 'greeter'")
    importing.createProjectSubFile("another-build/build.gradle", "plugins { id 'java' }\n" +
                                                       "group = 'test'")
    importing.createProjectSubFile("another-build/src/main/java/com/example/greeter/Greeter.java", "package com.example.greeter;\n" +
                                                                        "\n" +
                                                                        "public class Greeter {\n" +
                                                                        "    public static void greet(String greeting) {\n" +
                                                                        "        System.out.println(greeting);\n" +
                                                                        "    }\n" +
                                                                        "}\n")

    importing.createSettingsFile("rootProject.name = 'buildSrc-composite-dependency'\n" +
                       "includeBuild 'another-build'")
    importing.importProject("import my.GreetingTask\n" +
                  "tasks.create('greet', GreetingTask) {\n" +
                  "    greeting.set(\"Hello\")\n" +
                  "}")
    importing.assertModules("buildSrc-composite-dependency",
                  "buildSrc-composite-dependency.buildSrc", "buildSrc-composite-dependency.buildSrc.main", "buildSrc-composite-dependency.buildSrc.test",
                  "another-build", "another-build.main", "another-build.test")

    importing.assertModuleModuleDeps("buildSrc-composite-dependency.buildSrc.main", "another-build.main")
    importing.assertModuleModuleDepScope("buildSrc-composite-dependency.buildSrc.main", "another-build.main", DependencyScope.COMPILE)
  }

  @Test
  fun `test buildSrc with included projects name duplication`() {
    importing.createSettingsFile("""
      includeBuild('build1')
      includeBuild('build2')
      """.trimIndent())
    importing.createProjectSubFile("buildSrc/settings.gradle")
    val build1SettingsFile = importing.createProjectSubFile("build1/settings.gradle") // fist create file so that next call importing.projectRoot.findChild("build1") finds the dir
    importing.setFileContent(build1SettingsFile, importing.including(importing.projectRoot.findChild("build1"), "app"), false)

    importing.createProjectSubFile("build2/buildSrc/build.gradle")
    importing.createProjectSubFile("build2/settings.gradle", importing.including(importing.projectRoot.findChild("build2"), "app"))

    importing.importProject("")
    importing.assertModules("project",
                  "project.buildSrc", "project.buildSrc.main", "project.buildSrc.test",
                  "build1", "build1.app",
                  "build2", "build2.app",
                  "build2.buildSrc", "build2.buildSrc.main", "build2.buildSrc.test")
  }


  @Test
  @TargetVersions("8.0+")
  fun `test composite members included in build Src are properly imported`() {
    //importing.createProjectSubFile("gradle.properties", "org.gradle.jvmargs=-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=5005")
    importing.createSettingsFile("""
      rootProject.name = "A"
    """.trimIndent())

    importing.createProjectSubFile("buildSrc/settings.gradle", "includeBuild('../buildSrcIncluded')")
    importing.createProjectSubFile("buildSrcIncluded/settings.gradle", "rootProject.name='includedFromBuildSrc'")

    importing.importProject("")
    importing.assertModules(
      "A",
      "A.buildSrc", "A.buildSrc.main", "A.buildSrc.test",
      "buildSrcIncluded",
    )
  }

  /*

  Builds inclusion and buildSrc presence graph

   A--> B--> D--> buildSrc
   |    └--> buildSrc
   |
   └--> C--> D--> buildSrc
        └--> buildSrc
   */
  @Test
  @TargetVersions("8.0+")
  fun `test buildSrc in a composite with build names duplication`() {
    importing.createSettingsFile("""
      rootProject.name = "A"
      includeBuild("B")
      includeBuild("C")
    """.trimIndent())

    importing.createProjectSubFile("B/settings.gradle", """
      rootProject.name = "B"
      includeBuild("D")
    """.trimIndent())

    importing.createProjectSubFile("B/buildSrc/settings.gradle", "")

    importing.createProjectSubFile("B/D/settings.gradle", "rootProject.name = 'D'")
    importing.createProjectSubFile("B/D/buildSrc/settings.gradle", "")


    importing.createProjectSubFile("C/settings.gradle", """
      rootProject.name = "C"
      includeBuild("D")
    """.trimIndent())

    importing.createProjectSubFile("C/buildSrc/settings.gradle", "")

    importing.createProjectSubFile("C/D/settings.gradle", "rootProject.name = 'D'")
    importing.createProjectSubFile("C/D/buildSrc/settings.gradle", "")

    importing.importProject("")
    importing.assertModules("A", "B", "B.D", "C", "C.D",
                  "B.buildSrc", "B.buildSrc.main", "B.buildSrc.test",
                  "B.D.buildSrc", "B.D.buildSrc.main", "B.D.buildSrc.test",
                  "C.buildSrc", "C.buildSrc.main", "C.buildSrc.test",
                  "C.D.buildSrc", "C.D.buildSrc.main", "C.D.buildSrc.test",
    )
  }

  private fun assertBuildScriptClassPathContains(moduleName: String, expectedEntries: Collection<VirtualFile>) {
    val module = ModuleManager.getInstance(importing.project).findModuleByName(moduleName)
    val modulePath = ExternalSystemApiUtil.getExternalProjectPath(module)
                     ?: throw AssertionFailedError("Could not find external project path for module '$moduleName'")
    val entries = GradleBuildClasspathManager.getInstance(importing.project).getModuleClasspathEntries(modulePath)
    assertThat(entries).containsAll(expectedEntries)
  }

  private fun listSourceFoldersOf(moduleName: String): Collection<VirtualFile> {
    val module = ModuleManager.getInstance(importing.project).findModuleByName(moduleName)!!
    return ModuleRootManager.getInstance(module).sourceRoots.toList()
  }
}