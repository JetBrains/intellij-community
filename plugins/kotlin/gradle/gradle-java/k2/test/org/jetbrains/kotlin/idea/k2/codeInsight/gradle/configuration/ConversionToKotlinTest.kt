// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeInsight.gradle.configuration

import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.module.ModuleManager
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinGradleImportingVersionsSource
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.kotlinGradleImportingFixture
import org.jetbrains.kotlin.idea.compiler.configuration.IdeKotlinVersion
import org.jetbrains.kotlin.idea.configuration.KotlinProjectConfigurator
import org.jetbrains.kotlin.idea.configuration.NotificationMessageCollector
import org.jetbrains.kotlin.idea.configuration.getCanBeConfiguredModules
import org.jetbrains.kotlin.idea.configuration.getKotlinVersionsAndModules
import org.jetbrains.kotlin.idea.gradleJava.configuration.KotlinGradleModuleConfigurator
import org.jetbrains.kotlin.tools.projectWizard.compatibility.GradleToPluginsCompatibilityStore
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@KotlinGradleImportingVersionsSource
class ConversionToKotlinTest(gradleVersion: String) {

    private val kotlinGradle by kotlinGradleImportingFixture(gradleVersion) { it.testDataDirName = "kotlinVersionUplift" }
    private val importing get() = kotlinGradle.importing

    private lateinit var foojayPropertyMap: Map<String, String>
    @BeforeEach
    fun setUp() {
        val defaultFoojayVersion = GradleToPluginsCompatibilityStore.getDefaultFoojayVersion()
        foojayPropertyMap = mapOf("FOOJAY_VERSION" to defaultFoojayVersion)
    }

    private fun runSimpleTestcase(kotlinVersion: String) {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val rootModule = ModuleManager.getInstance(importing.project).findModuleByName("project")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)
                configurator.configureWithVersion(
                    importing.project,
                    listOf(rootModule),
                    IdeKotlinVersion.get(kotlinVersion),
                    collector,
                    kotlinVersionsAndModules,
                )
                kotlinGradle.checkFiles(files, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testRootModuleContainsAnotherKotlinVersion() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val subModule = ModuleManager.getInstance(importing.project).findModuleByName("project.app")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)
                configurator.configureWithVersion(
                    importing.project,
                    listOf(subModule),
                    IdeKotlinVersion.get("2.2.0"),
                    collector,
                    kotlinVersionsAndModules,
                )

                val subModules = listOf("app", "app1")
                kotlinGradle.checkFilesInMultimoduleProject(files, subModules, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testRootAndSubmoduleContainTheSameKotlinVersion() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val subModule = ModuleManager.getInstance(importing.project).findModuleByName("project.app")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)
                configurator.configureWithVersion(
                  importing.project,
                  listOf(subModule),
                  IdeKotlinVersion.get("2.2.20"),
                  collector,
                  kotlinVersionsAndModules,
                )

                val subModules = listOf("app", "app1")
                kotlinGradle.checkFilesInMultimoduleProject(files, subModules, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureProjectWithoutSubmodulesGroovy() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val rootModule = ModuleManager.getInstance(importing.project).findModuleByName("project")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)
                configurator.configureWithVersion(
                  importing.project,
                  listOf(rootModule),
                  IdeKotlinVersion.get("2.3.0"),
                  collector,
                  kotlinVersionsAndModules,
                )
                kotlinGradle.checkFiles(files, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureProjectWithoutSubmodulesKts() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val rootModule = ModuleManager.getInstance(importing.project).findModuleByName("project")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)
                configurator.configureWithVersion(
                  importing.project,
                  listOf(rootModule),
                  IdeKotlinVersion.get("2.3.0"),
                  collector,
                  kotlinVersionsAndModules,
                )
                kotlinGradle.checkFiles(files, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testAddVersionToRootIfNoSettingsFile() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val rootModule = ModuleManager.getInstance(importing.project).findModuleByName("project")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)
                configurator.configureWithVersion(
                  importing.project,
                  listOf(rootModule),
                  IdeKotlinVersion.get("2.3.20"),
                  collector,
                  kotlinVersionsAndModules,
                )
                kotlinGradle.checkFiles(files, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testInheritVersionFromRootBuildScript() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val subModule = ModuleManager.getInstance(importing.project).findModuleByName("project.app")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)
                configurator.configureWithVersion(
                  importing.project,
                  listOf(subModule),
                  IdeKotlinVersion.get("2.2.0"),
                  collector,
                  kotlinVersionsAndModules,
                )

                val subModules = listOf("app")
                kotlinGradle.checkFilesInMultimoduleProject(files, subModules, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testInheritVersionFromSettingsFile() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val subModule = ModuleManager.getInstance(importing.project).findModuleByName("project.app")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)
                configurator.configureWithVersion(
                  importing.project,
                  listOf(subModule),
                  IdeKotlinVersion.get("2.2.20"),
                  collector,
                  kotlinVersionsAndModules,
                )

                val subModules = listOf("app")
                kotlinGradle.checkFilesInMultimoduleProject(files, subModules, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testAddKotlinToSubmoduleAndNotToRootBuildGradle() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val subModule = ModuleManager.getInstance(importing.project).findModuleByName("project.app")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)
                configurator.configureWithVersion(
                  importing.project,
                  listOf(subModule),
                  IdeKotlinVersion.get("2.3.0"),
                  collector,
                  kotlinVersionsAndModules,
                )

                val subModules = listOf("app")
                kotlinGradle.checkFilesInMultimoduleProject(files, subModules, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testGroovyModuleInKotlinProject() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val rootModule = ModuleManager.getInstance(importing.project).findModuleByName("project")!!
                val subModule = ModuleManager.getInstance(importing.project).findModuleByName("project.app")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)
                configurator.configureWithVersion(
                  importing.project,
                  listOf(subModule, rootModule),
                  IdeKotlinVersion.get("2.3.20"),
                  collector,
                  kotlinVersionsAndModules,
                )

                val subModules = listOf("app")
                kotlinGradle.checkFilesInMultimoduleProject(files, subModules, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testKotlinModuleInGroovyProject() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val rootModule = ModuleManager.getInstance(importing.project).findModuleByName("project")!!
                val subModule = ModuleManager.getInstance(importing.project).findModuleByName("project.app")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)
                configurator.configureWithVersion(
                  importing.project,
                  listOf(subModule, rootModule),
                  IdeKotlinVersion.get("2.3.20"),
                  collector,
                  kotlinVersionsAndModules,
                )

                val subModules = listOf("app")
                kotlinGradle.checkFilesInMultimoduleProject(files, subModules, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureGroovyModuleInKotlinProject() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val subModule = ModuleManager.getInstance(importing.project).findModuleByName("project.app")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)
                configurator.configureWithVersion(
                  importing.project,
                  listOf(subModule),
                  IdeKotlinVersion.get("2.2.0"),
                  collector,
                  kotlinVersionsAndModules,
                )

                val subModules = listOf("app")
                kotlinGradle.checkFilesInMultimoduleProject(files, subModules, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureKotlinModuleInGroovyProject() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val subModule = ModuleManager.getInstance(importing.project).findModuleByName("project.app")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)
                configurator.configureWithVersion(
                  importing.project,
                  listOf(subModule),
                  IdeKotlinVersion.get("2.2.0"),
                  collector,
                  kotlinVersionsAndModules,
                )

                val subModules = listOf("app")
                kotlinGradle.checkFilesInMultimoduleProject(files, subModules, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsFileHasPluginManagementGroovy() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val rootModule = ModuleManager.getInstance(importing.project).findModuleByName("project")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)
                configurator.configureWithVersion(
                  importing.project,
                  listOf(rootModule),
                  IdeKotlinVersion.get("2.2.20"),
                  collector,
                  kotlinVersionsAndModules,
                )
                kotlinGradle.checkFiles(files, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsFileHasPluginManagementKts() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val rootModule = ModuleManager.getInstance(importing.project).findModuleByName("project")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)
                configurator.configureWithVersion(
                  importing.project,
                  listOf(rootModule),
                  IdeKotlinVersion.get("2.2.20"),
                  collector,
                  kotlinVersionsAndModules,
                )
                kotlinGradle.checkFiles(files, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testProjectWithoutRootBuildScriptAndWithDifferentKotlinVersion() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val moduleApp = ModuleManager.getInstance(importing.project).findModuleByName("project.app")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)
                configurator.configureWithVersion(
                    importing.project,
                    listOf(moduleApp),
                    IdeKotlinVersion.get("2.3.0-RC"),
                    collector,
                    kotlinVersionsAndModules,
                )

                val subModules = listOf("app", "app1")
                kotlinGradle.checkFilesInMultimoduleProject(files, subModules, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testProjectWithoutRootBuildScriptAndWithSameKotlinVersion() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val moduleApp = ModuleManager.getInstance(importing.project).findModuleByName("project.app")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)
                configurator.configureWithVersion(
                    importing.project,
                    listOf(moduleApp),
                    IdeKotlinVersion.get("2.3.20"),
                    collector,
                    kotlinVersionsAndModules,
                )

                val subModules = listOf("app", "app1")
                kotlinGradle.checkFilesInMultimoduleProject(files, subModules, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testBuildScriptWithWhitespacesKts() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val moduleApp = ModuleManager.getInstance(importing.project).findModuleByName("project.app")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)
                configurator.configureWithVersion(
                    importing.project,
                    listOf(moduleApp),
                    IdeKotlinVersion.get("2.2.0"),
                    collector,
                    kotlinVersionsAndModules,
                )

                val subModules = listOf("app", "app1")
                kotlinGradle.checkFilesInMultimoduleProject(files, subModules, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testReusePluginManagementVersionGroovy() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val moduleApp = ModuleManager.getInstance(importing.project).findModuleByName("project")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)
                configurator.configureWithVersion(
                    importing.project,
                    listOf(moduleApp),
                    IdeKotlinVersion.get("2.2.20"),
                    collector,
                    kotlinVersionsAndModules,
                )
                kotlinGradle.checkFiles(files, foojayPropertyMap)
            }
        }
    }


    @Test
    @TargetVersions("7.6+")
    fun testReusePluginManagementVersionKts() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val moduleApp = ModuleManager.getInstance(importing.project).findModuleByName("project")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)
                configurator.configureWithVersion(
                    importing.project,
                    listOf(moduleApp),
                    IdeKotlinVersion.get("2.2.20"),
                    collector,
                    kotlinVersionsAndModules,
                )
                kotlinGradle.checkFiles(files, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testDontReusePluginManagementDiffVersionGroovy() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val moduleApp = ModuleManager.getInstance(importing.project).findModuleByName("project")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)
                configurator.configureWithVersion(
                    importing.project,
                    listOf(moduleApp),
                    IdeKotlinVersion.get("2.3.0"),
                    collector,
                    kotlinVersionsAndModules,
                )
                kotlinGradle.checkFiles(files, foojayPropertyMap)
            }
        }
    }


    @Test
    @TargetVersions("7.6+")
    fun testDontReusePluginManagementDiffVersionKts() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val moduleApp = ModuleManager.getInstance(importing.project).findModuleByName("project")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)
                configurator.configureWithVersion(
                    importing.project,
                    listOf(moduleApp),
                    IdeKotlinVersion.get("2.3.0"),
                    collector,
                    kotlinVersionsAndModules,
                )
                kotlinGradle.checkFiles(files, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureKotlinConventionPluginsGroovy() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val module = ModuleManager.getInstance(importing.project).findModuleByName("conventions.javamodule")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)
                configurator.configureWithVersion(
                    importing.project,
                    listOf(module),
                    IdeKotlinVersion.get("2.3.20"),
                    collector,
                    kotlinVersionsAndModules,
                )

                val subModules = listOf("javamodule", "kotlinmodule", "buildSrc")
                kotlinGradle.checkFilesInMultimoduleProject(files, subModules, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureKotlinConventionPluginsKotlin() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val module = ModuleManager.getInstance(importing.project).findModuleByName("conventions.javamodule")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)

                configurator.configureWithVersion(
                    importing.project,
                    listOf(module),
                    IdeKotlinVersion.get("2.3.20"),
                    collector,
                    kotlinVersionsAndModules,
                )

                val subModules = listOf("javamodule", "kotlinmodule", "buildSrc")
                kotlinGradle.checkFilesInMultimoduleProject(files, subModules, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testIgnoreConventionPluginKotlinGroovy() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val module = ModuleManager.getInstance(importing.project).findModuleByName("conventions.javamodule")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)

                // buildSrc Kotlin version should be ignored
                assertTrue(kotlinVersionsAndModules.isEmpty())

                configurator.configureWithVersion(
                    importing.project,
                    listOf(module),
                    IdeKotlinVersion.get("2.2.0"),
                    collector,
                    kotlinVersionsAndModules,
                )

                val subModules = listOf("javamodule", "buildSrc")
                kotlinGradle.checkFilesInMultimoduleProject(files, subModules, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testIgnoreConventionPluginKotlinKts() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val module = ModuleManager.getInstance(importing.project).findModuleByName("conventions.javamodule")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, rootModuleKotlinVersion) = getKotlinVersionsAndModules(importing.project, configurator)

                // buildSrc Kotlin version should be ignored
                assertTrue(kotlinVersionsAndModules.isEmpty())

                configurator.configureWithVersion(
                    importing.project,
                    listOf(module),
                    IdeKotlinVersion.get("1.9.0"),
                    collector,
                    kotlinVersionsAndModules,
                )

                val subModules = listOf("javamodule", "buildSrc")
                kotlinGradle.checkFilesInMultimoduleProject(files, subModules, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testIgnoreConventionPluginKotlinGroovy2() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            val module = ModuleManager.getInstance(importing.project).findModuleByName("conventions.javamodule")!!
            val configurator = findGradleModuleConfigurator()
            //buildSrc should be ignored
            assertTrue(getCanBeConfiguredModules(importing.project, configurator).none { it.name.contains("buildSrc") })

            runWriteAction {
                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)

                // buildSrc Kotlin version should be ignored
                assertTrue(kotlinVersionsAndModules.isEmpty())

                configurator.configureWithVersion(
                    importing.project,
                    listOf(module),
                    IdeKotlinVersion.get("2.2.0"),
                    collector,
                    kotlinVersionsAndModules,
                )

                val subModules = listOf("javamodule", "buildSrc")
                kotlinGradle.checkFilesInMultimoduleProject(files, subModules, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testIgnoreConventionPluginKotlinKts2() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            val module = ModuleManager.getInstance(importing.project).findModuleByName("conventions.javamodule")!!
            val configurator = findGradleModuleConfigurator()
            //buildSrc should be ignored
            assertTrue(getCanBeConfiguredModules(importing.project, configurator).none { it.name.contains("buildSrc") })

            runWriteAction {

                val collector = NotificationMessageCollector.create(importing.project)
                val (kotlinVersionsAndModules, _) = getKotlinVersionsAndModules(importing.project, configurator)

                // buildSrc Kotlin version should be ignored
                assertTrue(kotlinVersionsAndModules.isEmpty())

                configurator.configureWithVersion(
                    importing.project,
                    listOf(module),
                    IdeKotlinVersion.get("2.2.0"),
                    collector,
                    kotlinVersionsAndModules,
                )

                val subModules = listOf("javamodule", "buildSrc")
                kotlinGradle.checkFilesInMultimoduleProject(files, subModules, foojayPropertyMap)
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testApplyFalseGroovy() {
        runSimpleTestcase("2.2.20")
    }

    @Test
    @TargetVersions("7.6+")
    fun testApplyFalseKts() {
        runSimpleTestcase("2.2.20")
    }

    @Test
    @TargetVersions("7.6+")
    fun testApplyFalseAndVersionGroovy() {
        runSimpleTestcase("2.3.0")
    }

    @Test
    @TargetVersions("7.6+")
    fun testApplyFalseAndVersionKts() {
        runSimpleTestcase("2.3.0")
    }

    @Test
    @TargetVersions("7.6+")
    fun testApplyFalseAndVersion2Groovy() {
        runSimpleTestcase("2.3.0")
    }


    @Test
    @TargetVersions("7.6+")
    fun testApplyFalseAndVersion2Kts() {
        runSimpleTestcase("2.3.0")
    }

    /**
     * This test fails expectedly because the root module contains 1.8.0 and a submodule contains 1.7.0:
     * Error resolving plugin [id: 'org.jetbrains.kotlin.jvm', version: '1.7.0']
     * > The request for this plugin could not be satisfied because the plugin is already on the classpath with a different version (1.8.0).
     *
     * Maybe we'll want to fix it in the future.
     */
    /*    @Test
    @TargetVersions("7.6+")
    fun testRootModuleAndSubModuleContainsSameKotlinVersionAndSubmoduleDifferent() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                val subModule = ModuleManager.getInstance(importing.project).findModuleByName("project.app")!!
                val configurator = findGradleModuleConfigurator()
                val collector = NotificationMessageCollector.create(importing.project)
                val kotlinVersionsAndModules = getKotlinVersionsAndModules(importing.project, configurator)
                configurator.configureWithVersion(importing.project, listOf(subModule), IdeKotlinVersion.get("1.8.0"), collector, kotlinVersionsAndModules)

                val subModules = listOf("app", "app1, app2")
                kotlinGradle.checkFilesInMultimoduleProject(files, subModules, foojayValueMap)
            }
        }
    }*/

    private fun findGradleModuleConfigurator(): KotlinGradleModuleConfigurator {
        return KotlinProjectConfigurator.EP_NAME.findExtensionOrFail(KotlinGradleModuleConfigurator::class.java)
    }

}