// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeInsight.gradle.configuration

import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.ide.util.PropertiesComponent
import com.intellij.notification.Notification
import com.intellij.notification.Notifications
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.task.TaskData
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.project.modules
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.roots.ExternalLibraryDescriptor
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.containers.ContainerUtil
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.kotlin.config.LanguageFeature
import org.jetbrains.kotlin.idea.base.projectStructure.ExternalCompilerVersionProvider
import org.jetbrains.kotlin.idea.base.projectStructure.toModuleGroup
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinGradleImportingTestFixture
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinGradleImportingVersionsSource
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.kotlinGradleImportingFixture
import org.jetbrains.kotlin.idea.compiler.configuration.IdeKotlinVersion
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinPluginLayout
import org.jetbrains.kotlin.idea.configuration.ConfigurationResultBuilder
import org.jetbrains.kotlin.idea.configuration.ConfigureKotlinStatus
import org.jetbrains.kotlin.idea.configuration.KotlinProjectConfigurator
import org.jetbrains.kotlin.idea.configuration.NotificationMessageCollector
import org.jetbrains.kotlin.idea.configuration.getAbleToRunConfigurators
import org.jetbrains.kotlin.idea.configuration.getCanBeConfiguredModules
import org.jetbrains.kotlin.idea.configuration.getCanBeConfiguredModulesWithKotlinFiles
import org.jetbrains.kotlin.idea.configuration.getConfigurationPossibilitiesForConfigureNotification
import org.jetbrains.kotlin.idea.configuration.getKotlinVersionsAndModules
import org.jetbrains.kotlin.idea.configuration.notifications.LAST_BUNDLED_KOTLIN_COMPILER_VERSION_PROPERTY_NAME
import org.jetbrains.kotlin.idea.configuration.notifications.dropHotfixPart
import org.jetbrains.kotlin.idea.configuration.notifications.showNewKotlinCompilerAvailableNotificationIfNeeded
import org.jetbrains.kotlin.idea.gradleCodeInsightCommon.KotlinWithGradleConfigurator
import org.jetbrains.kotlin.idea.gradleJava.configuration.KaptGradleKotlinCompilerPluginProjectConfigurator
import org.jetbrains.kotlin.idea.gradleJava.configuration.KotlinGradleModuleConfigurator
import org.jetbrains.kotlin.idea.migration.KotlinMigrationBundle
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.kotlin.tools.projectWizard.compatibility.GradleToPluginsCompatibilityStore
import org.jetbrains.plugins.gradle.execution.test.runner.GradleTestTasksProvider
import org.jetbrains.plugins.gradle.service.project.GradleProjectResolverUtil
import org.jetbrains.plugins.gradle.service.project.GradleProjectResolverUtil.getGradleIdentityPathOrNull
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import org.junit.jupiter.params.ParameterizedClass
import java.util.concurrent.Callable
import java.util.concurrent.atomic.AtomicInteger

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@KotlinGradleImportingVersionsSource
class GradleConfiguratorTest(gradleVersion: String) {

    private val kotlinGradle by kotlinGradleImportingFixture(gradleVersion) { it.testDataDirName = "configurator" }
    private val importing get() = kotlinGradle.importing
    private lateinit var foojayPropertyMap: Map<String, String>
    @BeforeEach
    fun setUp() {
        val defaultFoojayVersion = GradleToPluginsCompatibilityStore.getDefaultFoojayVersion()
        foojayPropertyMap = mapOf("FOOJAY_VERSION" to defaultFoojayVersion)
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testProjectWithModule() {
        val propertyKey = LAST_BUNDLED_KOTLIN_COMPILER_VERSION_PROPERTY_NAME
        val propertiesComponent = PropertiesComponent.getInstance()

        val kotlinVersion = KotlinPluginLayout.standaloneCompilerVersion
        val notificationText = KotlinMigrationBundle.message(
            "kotlin.external.compiler.updates.notification.content.0",
            kotlinVersion.kotlinVersion,
        )

        val counter = AtomicInteger(0)
        try {
            val connection = importing.project.messageBus.connect(importing.testRootDisposable)
            connection.subscribe(Notifications.TOPIC, object : Notifications {
                override fun notify(notification: Notification) {
                    if (notificationText == notification.content) {
                        counter.incrementAndGet()
                    }
                }
            })

            propertiesComponent.unsetValue(propertyKey)
            assertFalse(propertiesComponent.isValueSet(propertyKey))

            connection.deliverImmediately()
            assertEquals(0, counter.get())

            kotlinGradle.importProjectFromTestData()

            runInEdtAndWait {
                runWriteAction {
                    // Create not configured build.gradle for project
                    importing.project.guessProjectDir()!!.createChildData(null, "build.gradle")

                    val module = ModuleManager.getInstance(importing.project).findModuleByName("project.app")!!
                    val moduleGroup = module.toModuleGroup()
                    // We have a Kotlin runtime in build.gradle but not in the classpath, so it doesn't make sense
                    // to suggest configuring it
                    assertEquals(ConfigureKotlinStatus.BROKEN, findGradleModuleConfigurator().getStatus(moduleGroup))
                }
            }

            val externalCompilerVersion = ExternalCompilerVersionProvider.findLatest(importing.project)
            assertEquals(
                IdeKotlinVersion.get(KotlinGradleImportingTestFixture.LATEST_STABLE_GRADLE_PLUGIN_VERSION),
                externalCompilerVersion
            )

            // Should show notification if the bundled version > external compiler version
            val shouldShowNotification =
                kotlinVersion.isRelease && kotlinVersion.kotlinVersion.dropHotfixPart > externalCompilerVersion!!.kotlinVersion
            val expectedCountAfter = if (shouldShowNotification) 1 else 0
            runInEdtAndWait { NonBlockingReadActionImpl.waitForAsyncTaskCompletion() }
            connection.deliverImmediately() // the first notification from import action
            assertEquals(expectedCountAfter, counter.get())

            showNewKotlinCompilerAvailableNotificationIfNeeded(importing.project)

            runInEdtAndWait { NonBlockingReadActionImpl.waitForAsyncTaskCompletion() }
            connection.deliverImmediately()

            showNewKotlinCompilerAvailableNotificationIfNeeded(importing.project)

            runInEdtAndWait { NonBlockingReadActionImpl.waitForAsyncTaskCompletion() }
            connection.deliverImmediately()
            assertEquals(expectedCountAfter, counter.get())

            assertEquals(shouldShowNotification, propertiesComponent.isValueSet(propertyKey))
        } finally {
            propertiesComponent.unsetValue(propertyKey)
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testProjectWithSubmodule() {
        kotlinGradle.importProjectFromTestData()
        runInEdtAndWait {
            runWriteAction {
                val module = ModuleManager.getInstance(importing.project).findModuleByName("project.submodule.main")!!
                val moduleGroup = module.toModuleGroup()
                assertEquals(ConfigureKotlinStatus.CAN_BE_CONFIGURED, findGradleModuleConfigurator().getStatus(moduleGroup))
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testProjectWithSubmoduleKts() {
        kotlinGradle.importProjectFromTestData()
        runInEdtAndWait {
            runWriteAction {
                val module = ModuleManager.getInstance(importing.project).findModuleByName("project.submodule.main")!!
                val moduleGroup = module.toModuleGroup()
                assertEquals(ConfigureKotlinStatus.CAN_BE_CONFIGURED, findGradleModuleConfigurator().getStatus(moduleGroup))
            }
        }
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testConfigure10() {
        doTest("1.0.6", listOf("project.app")) { files ->
            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    @TargetVersions("<=6.8.3")
    fun testConfigureKotlinWithPluginsBlock() {
        doTest("1.0.6", listOf("project.app")) { files ->
            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    fun testConfigureKotlinDevVersion() {
        doTest("1.2.60-dev-286", listOf("project.app")) { files ->
            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    fun testConfigureGradleKtsKotlinDevVersion() {
        doTest("1.2.60-dev-286", listOf("project.app")) { files ->
            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    @TargetVersions("<=6.8.3")
    fun testConfigureJvmWithBuildGradle() {
        doTest("1.2.40", listOf("project.app")) { files ->
            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    @TargetVersions("<=6.8.3")
    fun testConfigureJvmWithBuildGradleKts() {
        doTest("1.2.40", listOf("project.app")) { files ->
            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    @TargetVersions("5.6.4 <=> 6.8.3")
    fun testConfigureJvmMilestoneWithBuildGradle() {
        doTest("1.6.20-M1", listOf("project.app")) { files ->
            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    @TargetVersions("5.6.4 <=> 6.8.3")
    fun testConfigureJvmMilestoneWithBuildGradleKts() {
        doTest("1.6.20-M1", listOf("project.app")) { files ->
            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    @TargetVersions("<=6.8.3")
    fun testConfigureJvmKotlin17WithBuildGradleSourceCompat16() { // jvmTarget = 1.8 expected to be used instead of 1.6
        doTest("1.7.0", listOf("project.app")) { files ->
            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    @TargetVersions("<=6.8.3")
    fun testConfigureJvmKotlin17WithBuildGradleTargetCompat16() { // jvmTarget = 1.8 expected to be used instead of 1.6
        doTest("1.7.0", listOf("project.app")) { files ->
            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureAllModulesInJvmProjectGroovy() {
        doTest("2.3.20", listOf("project", "project.app")) { files ->
            val subModules = listOf("app")
            kotlinGradle.checkFilesInMultimoduleProject(files, subModules)
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureAllModulesInJvmProjectKts() {
        doTest("2.3.20", listOf("project", "project.app")) { files ->
            val subModules = listOf("app")
            kotlinGradle.checkFilesInMultimoduleProject(files, subModules)
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureAllModulesWithRepositoriesInAllprojectsKts() {
        // project (Kotlin DSL): allprojects { repositories { mavenCentral() } }
        // └── app (Kotlin DSL): inherits repositories from project
        // Both modules are covered by allprojects, so the configurator does not add repositories blocks.
        doTest("2.3.20", listOf("project", "project.app")) { files ->
            val subModules = listOf("app")
            kotlinGradle.checkFilesInMultimoduleProject(files, subModules)
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureAllModulesWithRepositoriesNestedInAllprojectsKts() {
        // Repositories nested in buildscript configure plugin resolution, not project dependencies.
        // Both projects still need a top-level dependency repositories block.
        doTest("2.3.20", listOf("project", "project.app")) { files ->
            val subModules = listOf("app")
            kotlinGradle.checkFilesInMultimoduleProject(files, subModules)
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureAllModulesWithRepositoriesInSubprojectsKts() {
        // project (Kotlin DSL): subprojects { repositories { mavenCentral() } }
        // └── app (Kotlin DSL): inherits repositories from project
        // The root project is not covered by subprojects, so the configurator adds its own repositories block.
        doTest("2.3.20", listOf("project", "project.app")) { files ->
            val subModules = listOf("app")
            kotlinGradle.checkFilesInMultimoduleProject(files, subModules)
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureAllModulesWithRepositoriesInAllprojectsGroovy() {
        // project (Groovy): allprojects { repositories { mavenCentral() } }
        // └── app (Groovy): inherits repositories from project
        // Both modules are covered by allprojects, so the configurator does not add repositories blocks.
        doTest("2.3.20", listOf("project", "project.app")) { files ->
            val subModules = listOf("app")
            kotlinGradle.checkFilesInMultimoduleProject(files, subModules)
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureAllModulesWithRepositoriesInSubprojectsGroovy() {
        // project (Groovy): subprojects { repositories { mavenCentral() } }
        // └── app (Groovy): inherits repositories from project
        // The root project is not covered by subprojects, so the configurator adds its own repositories block.
        doTest("2.3.20", listOf("project", "project.app")) { files ->
            val subModules = listOf("app")
            kotlinGradle.checkFilesInMultimoduleProject(files, subModules)
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureAllModulesWithRepositoriesInSubprojectsDeepMixed() {
        // project (Groovy): subprojects { repositories { mavenCentral() } }
        // └── app (Kotlin DSL, projectDir = modules/app): inherits repositories from project
        //     └── feature (Groovy, projectDir = components/feature): inherits repositories from project
        // The Gradle hierarchy is deliberately different from the physical directory hierarchy.
        // The root project does not inherit from subprojects, so the configurator adds its own repositories block.
        doTest("2.3.20", listOf("project", "project.app", "project.app.feature")) { files ->
            val subModules = listOf("modules/app", "components/feature")
            kotlinGradle.checkFilesInMultimoduleProject(files, subModules)
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureAllModulesWithRepositoriesInIntermediateSubprojects() {
        // project (Groovy): no repositories configuration
        // └── app (Groovy): subprojects { repositories { mavenCentral() } }
        //     └── feature (Groovy): inherits repositories from app
        // Only `feature` inherits repositories, and it inherits them from the intermediate `app`, not from the root.
        // Detecting this requires walking the whole Gradle hierarchy, so `project` and `app` get their own
        // repositories block while `feature` does not.
        doTest("2.3.20", listOf("project", "project.app", "project.app.feature")) { files ->
            val subModules = listOf("app", "app/feature")
            kotlinGradle.checkFilesInMultimoduleProject(files, subModules)
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureAllModulesWithRepositoriesInAllprojectsAndIntermediateSubprojects() {
        // project (Groovy): allprojects { repositories { mavenCentral() } }
        // └── app (Groovy): inherits repositories from project and also configures them for its subprojects
        //     └── feature (Groovy): inherits repositories from both project and app
        // Every project already has an effective repository, so no top-level repositories blocks are added.
        doTest("2.3.20", listOf("project", "project.app", "project.app.feature")) { files ->
            val subModules = listOf("app", "app/feature")
            kotlinGradle.checkFilesInMultimoduleProject(files, subModules)
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureAllModulesWithRepositoriesNestedInAllprojectsGroovy() {
        // Repositories nested in buildscript configure buildscript dependencies,
        // not project dependencies. Both projects still need a top-level
        // dependency repositories block.
        doTest("2.3.20", listOf("project", "project.app")) { files ->
            val subModules = listOf("app")
            kotlinGradle.checkFilesInMultimoduleProject(files, subModules)
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureRootModuleInJvmProjectGroovy() {
        doTest("2.3.0", listOf("project")) { files ->
            val subModules = listOf("app")
            kotlinGradle.checkFilesInMultimoduleProject(files, subModules)
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureRootModuleInJvmProjectKts() {
        doTest("2.3.0", listOf("project")) { files ->
            val subModules = listOf("app")
            kotlinGradle.checkFilesInMultimoduleProject(files, subModules)
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesGroovyAbsentFailOnProjectRepos() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesGroovyAbsentPreferProject() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesGroovyAbsentPreferSettings() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesGroovyAssignment() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesGroovyDefaultModeAbsent() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesGroovyDefaultModeMavenCentral() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesGroovyDevVersionPreferSettings() {
        doSettingsRepositoriesTest("1.2.60-dev-286")
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesGroovyEmptyFailOnProjectRepos() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesGroovyEmptyPreferProject() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesGroovyEmptyPreferSettings() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesGroovyFullyQualifiedMode() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesGroovyImportedMode() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesGroovyMavenCentralFailOnProjectRepos() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesGroovyMavenCentralPreferProject() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesGroovyMavenCentralPreferSettings() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesGroovySet() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesKtsAbsentFailOnProjectRepos() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesKtsMavenCentralPreferProject() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesKtsMavenCentralPreferSettings() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("8.2+")
    fun testSettingsRepositoriesKtsAssignment() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesKtsDefaultModeMavenCentral() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesKtsDevVersionPreferSettings() {
        doSettingsRepositoriesTest("1.2.60-dev-286")
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesKtsDefaultModeAbsent() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesKtsEmptyFailOnProjectRepos() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesKtsAbsentPreferProject() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesKtsAbsentPreferSettings() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesKtsFullyQualifiedMode() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesKtsImportedMode() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesKtsMavenCentralFailOnProjectRepos() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesKtsEmptyPreferProject() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesKtsEmptyPreferSettings() {
        doSettingsRepositoriesTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testSettingsRepositoriesKtsSet() {
        doSettingsRepositoriesTest()
    }

    private fun doSettingsRepositoriesTest(kotlinVersion: String = "2.3.0") {
        doTest(kotlinVersion, listOf("project")) { files ->
            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureSubModuleInJvmProjectGroovy() {
        doTest("2.2.0", listOf("project.app")) { files ->
            val subModules = listOf("app")
            kotlinGradle.checkFilesInMultimoduleProject(files, subModules)
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureSubModuleInJvmProjectKts() {
        doTest("2.2.0", listOf("project.app")) { files ->
            val subModules = listOf("app")
            kotlinGradle.checkFilesInMultimoduleProject(files, subModules)
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureKaptWithImplementationProcessorKts() {
        doKaptConfiguratorTest()
    }

    private fun doTest(kotlinVersion: String, moduleNames: List<String>, check: (List<VirtualFile>) -> Unit) {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            val modules = moduleNames.map { ModuleManager.getInstance(importing.project).findModuleByName(it)!! }
            val configurator = findGradleModuleConfigurator()
            val collector = NotificationMessageCollector.create(importing.project)
            val kotlinVersionsAndModules = getKotlinVersionsAndModules(importing.project, configurator).first
            val notificationHolder = configurator.notificationHolder(importing.project)

            configurator.doInternalConfigure(
                project = importing.project,
                kotlinVersion = IdeKotlinVersion.get(kotlinVersion),
                modules = modules,
                collector = collector,
                notificationHolder = notificationHolder,
                kotlinVersionsAndModules = kotlinVersionsAndModules,
                modulesAndJvmTargets = emptyMap()
            )

            check(files)
        }
    }

    private fun doKaptConfiguratorTest() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            val module = ModuleManager.getInstance(importing.project).findModuleByName("project.app")!!
            KaptGradleKotlinCompilerPluginProjectConfigurator().configureModule(module, ConfigurationResultBuilder())
            kotlinGradle.checkFilesInMultimoduleProject(files, listOf("app"))
        }
    }

    private fun findGradleModuleConfigurator(): KotlinGradleModuleConfigurator {
        return KotlinProjectConfigurator.EP_NAME.findExtensionOrFail(KotlinGradleModuleConfigurator::class.java)
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testConfigureGSK() {
        doTest("1.1.2", listOf("project.app")) { files ->
            kotlinGradle.checkFiles(files)
        }
    }

    private fun runJvmToolchainTest() {
        doTest("2.3.20", listOf("project")) { files ->
            kotlinGradle.checkFiles(files, foojayPropertyMap)
        }
    }

    @Test
    @TargetVersions("7.6.x")
    fun testConfigureKotlinJvmToolchainOnlySourceCompat() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureKotlinJvmToolchainOnlySourceCompatKts() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6.x")
    fun testConfigureKotlinJvmToolchainSourceCompatWithDot() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureKotlinJvmToolchainDiffSourceAndTarget() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureKotlinJvmToolchainDiffSourceAndTargetKts() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6.x")
    fun testConfigureKotlinJvmToolchainMultipleTarget() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6.x")
    fun testConfigureKotlinJvmToolchainOnlyTargetCompat() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6.x")
    fun testTargetCompatibilityDefinedViaJavaDot() {
        runJvmToolchainTest()
    }

    /* This test doesn't work because configureEach is lazy and target compatibility is calculated on the base of installed on a machine JDK
    or using Gradle JDK. May be fixed in KTIJ-25827
     */
    /*    @Test
        @TargetVersions("5.6.4")
        fun testTakeTargetCompatibilityFromConfigureEachKts() {
            runJvmToolchainTest()
        }*/

    @Test
    @TargetVersions("7.6+")
    fun testConfigureKotlinJvmToolchainIgnoreIfJavaToolchain() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureKotlinJvmToolchainIgnoreIfJavaToolchainKts() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureKotlinJvmToolchainIgnoreIfJavaDotToolchain() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureKotlinJvmToolchainIgnoreIfJavaDotToolchainKts() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureKotlinJvmToolchainIgnoreIfJavaToolchainInOneLine() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureKotlinJvmToolchainIgnoreIfJavaToolchainInOneLineKts() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6+")
    fun testConfigureKotlinJvmToolchainSetterKts() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6.x")
    fun testConfigureKotlinVersionPluginManagementGradleProperties() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6.x")
    fun testConfigureKotlinVersionPluginManagementGradlePropertiesDifferentVersions() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6.x")
    fun testConfigureKotlinVersionPluginManagementGradlePropertiesGStringShortForm() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6.x")
    fun testConfigureKotlinVersionPluginManagementGradlePropertiesGStringWithBraces() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6.x")
    fun testConfigureKotlinVersionPluginManagementGradlePropertiesGStringWithSpaces() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6.x")
    fun testConfigureKotlinVersionPluginManagementGradlePropertiesProvider() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6.x")
    fun testConfigureKotlinVersionPluginManagementGradlePropertiesProviderGet() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6.x")
    fun testConfigureKotlinVersionPluginManagementGradlePropertiesKts() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6.x")
    fun testConfigureKotlinVersionPluginManagementGradlePropertiesProviderKts() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6.x")
    fun testConfigureKotlinVersionPluginManagementGradlePropertiesProviderGetKts() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testListNonConfiguredModules() {
        kotlinGradle.importProjectFromTestData()

        val configurator = findGradleModuleConfigurator()

        val (modules, ableToRunConfigurators) = ReadAction
            .nonBlocking(Callable { getConfigurationPossibilitiesForConfigureNotification(importing.project) })
            .executeSynchronously()
        assertTrue(ableToRunConfigurators.any { it is KotlinGradleModuleConfigurator })
        val moduleNames = modules.map { it.baseModule.name }
        assertThat(moduleNames).containsOnly("project.app")

        val moduleNamesFromConfigurator = ReadAction
            .nonBlocking(Callable { getCanBeConfiguredModules(importing.project, configurator).map { it.name } })
            .executeSynchronously()
        assertThat(moduleNamesFromConfigurator).containsOnly("project.app")

        val moduleNamesWithKotlinFiles = ReadAction
            .nonBlocking(Callable { getCanBeConfiguredModulesWithKotlinFiles(importing.project, configurator).map { it.name } })
            .executeSynchronously()
        assertThat(moduleNamesWithKotlinFiles).containsOnly("project.app")
    }

    private fun testProjectWithOneModule() {
        kotlinGradle.importProjectFromTestData()

        importing.project.modules.forEach {
            val configurators = ReadAction
                .nonBlocking(Callable { getAbleToRunConfigurators(it) })
                .executeSynchronously()
            when (it.name) {
                "project" -> {
                    assert(configurators.isEmpty())
                }

                "project.app", "project.app.main", "project.app.test" -> {
                    assert(configurators.singleOrNull() is KotlinGradleModuleConfigurator)
                }

                else -> {
                    fail("Unexpected module name: ${it.name}")
                }
            }
        }
    }

    @Test
    @TargetVersions("<7.6")
    fun testListNonConfiguredModulesConfigured() {
        testProjectWithOneModule()
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testListNonConfiguredModulesConfiguredWithImplementation() {
        testProjectWithOneModule()
    }

    @Test
    @TargetVersions("<7.6")
    fun testListNonConfiguredModulesConfiguredOnlyTest() {
        testProjectWithOneModule()
    }

    @Disabled
    @Test
    fun testTestTasksAreImported() {
        kotlinGradle.importProjectFromTestData()

        @Suppress("DEPRECATION")
        val testTasks = getTasksToRun(importing.testFixture.module)

        assertTrue(testTasks.isNotEmpty(), "There should be at least one test task")
    }

    @Deprecated("restored from org.jetbrains.plugins.gradle.execution.test.runner.GradleTestRunConfigurationProducer#getTasksToRun")
    fun getTasksToRun(module: Module): List<String> {
        for (provider in GradleTestTasksProvider.EP_NAME.extensions) {
            val tasks = provider.getTasks(module)
            if (!ContainerUtil.isEmpty(tasks)) {
                return tasks
            }
        }
        val externalProjectId = ExternalSystemApiUtil.getExternalProjectId(module)
            ?: return ContainerUtil.emptyList()
        val projectPath = ExternalSystemApiUtil.getExternalProjectPath(module)
            ?: return ContainerUtil.emptyList()
        val externalProjectInfo =
            ExternalSystemUtil.getExternalProjectInfo(module.project, GradleConstants.SYSTEM_ID, importing.projectPath)
                ?: return ContainerUtil.emptyList()
        val tasks: List<String>
        val gradlePath = getGradleIdentityPathOrNull(module)
            ?: return ContainerUtil.emptyList()
        val taskPrefix = if (StringUtil.endsWithChar(gradlePath, ':')) gradlePath else "$gradlePath:"
        val moduleNode = GradleProjectResolverUtil.findModule(externalProjectInfo.externalProjectStructure, importing.projectPath)
            ?: return ContainerUtil.emptyList()
        val taskNode: DataNode<TaskData>?
        val sourceSetId = StringUtil.substringAfter(externalProjectId, moduleNode.data.externalName + ':')
        taskNode = if (sourceSetId == null) {
            ExternalSystemApiUtil.findChild(moduleNode, ProjectKeys.TASK) { node: DataNode<TaskData> ->
                node.data.isTest &&
                        StringUtil.equals(
                            "test",
                            node.data.name
                        ) || StringUtil.equals(taskPrefix + "test", node.data.name)
            }
        } else {
            ExternalSystemApiUtil.findChild(
                moduleNode, ProjectKeys.TASK
            ) { node: DataNode<TaskData> ->
                node.data.isTest && StringUtil.startsWith(node.data.name, sourceSetId)
            }
        }
        if (taskNode == null) return ContainerUtil.emptyList()
        val taskName = taskNode.data.name.removePrefix(taskPrefix)
        tasks = listOf(taskName)
        return tasks.map { task: String -> taskPrefix + task }
    }

    @Test
    fun testAddNonKotlinLibraryGSK() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            importing.testFixture.project.executeWriteCommand("") {
                KotlinWithGradleConfigurator.addKotlinLibraryToModule(
                    importing.testFixture.module,
                    DependencyScope.COMPILE,
                    object : ExternalLibraryDescriptor("org.a.b", "lib", "1.0.0", "1.0.0") {
                        override fun getLibraryClassesRoots() = emptyList<String>()
                    })
            }

            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    fun testAddTestLibraryGSK() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            importing.testFixture.project.executeWriteCommand("") {
                KotlinWithGradleConfigurator.addKotlinLibraryToModule(
                    importing.testFixture.module,
                    DependencyScope.TEST,
                    object : ExternalLibraryDescriptor("junit", "junit", "4.12", "4.12") {
                        override fun getLibraryClassesRoots() = emptyList<String>()
                    })

                KotlinWithGradleConfigurator.addKotlinLibraryToModule(
                    importing.testFixture.module,
                    DependencyScope.TEST,
                    object : ExternalLibraryDescriptor("org.jetbrains.kotlin", "kotlin-test", "1.1.2", "1.1.2") {
                        override fun getLibraryClassesRoots() = emptyList<String>()
                    })
            }

            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    fun testAddLibraryGSK() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            importing.testFixture.project.executeWriteCommand("") {
                KotlinWithGradleConfigurator.addKotlinLibraryToModule(
                    importing.testFixture.module,
                    DependencyScope.COMPILE,
                    object : ExternalLibraryDescriptor("org.jetbrains.kotlin", "kotlin-reflect", "1.0.0", "1.0.0") {
                        override fun getLibraryClassesRoots() = emptyList<String>()
                    })
            }

            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testAddLanguageVersion() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                KotlinWithGradleConfigurator.changeLanguageVersion(importing.testFixture.module, "1.1", null, false)
            }

            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    fun testAddLanguageVersionModernKotlinSyntax() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                KotlinWithGradleConfigurator.changeLanguageVersion(importing.testFixture.module, "1.8", null, false)
            }

            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    fun testAddLanguageVersionGSK() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                KotlinWithGradleConfigurator.changeLanguageVersion(importing.testFixture.module, "1.1", null, false)
            }

            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    fun testAddLanguageVersionGSKModernKotlinSyntax() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                KotlinWithGradleConfigurator.changeLanguageVersion(importing.testFixture.module, "1.8", null, false)
            }

            kotlinGradle.checkFiles(files)
        }
    }

    private fun changeLanguageVersion(languageVersion: String) {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                KotlinWithGradleConfigurator.changeLanguageVersion(importing.testFixture.module, languageVersion, null, false)
            }

            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testAddLanguageVersionIfKotlinOptionsDslExistsGroovy() {
        changeLanguageVersion("1.1")
    }

    @Test
    fun testAddLanguageVersionIfKotlinOptionsDslExistsKts() {
        changeLanguageVersion("1.2")
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testAddLanguageVersionIfCompilerOptionsDslExistsGroovy() {
        changeLanguageVersion("1.3")
    }

    @Test
    fun testAddLanguageVersionIfCompilerOptionsDslExistsKts() {
        changeLanguageVersion("1.4")
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testDontTouchSameLanguageVersionInCompilerOptionsGroovy() {
        changeLanguageVersion("1.7")
    }

    @Test
    fun testDontTouchSameLanguageVersionInCompilerOptionsKts() {
        changeLanguageVersion("1.7")
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testDontTouchSameLanguageVersionInKotlinOptionsGroovy() {
        changeLanguageVersion("1.7")
    }

    @Test
    fun testDontTouchSameLanguageVersionInKotlinOptionsKts() {
        changeLanguageVersion("1.7")
    }

    private fun addLanguageFeature(feature: LanguageFeature, state: LanguageFeature.State = LanguageFeature.State.ENABLED) {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                KotlinWithGradleConfigurator.changeFeatureConfiguration(
                    importing.testFixture.module, feature, state, false
                )
            }

            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    fun testDontTouchSameFreeCompilerArgsInKotlinOptionsKts() {
        addLanguageFeature(LanguageFeature.InlineClasses)
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testDontTouchSameFreeCompilerArgsInKotlinOptionsGroovy() {
        addLanguageFeature(LanguageFeature.InlineClasses)
    }

    @Test
    fun testDontTouchSameFreeCompilerArgsInCompilerOptionsKts() {
        addLanguageFeature(LanguageFeature.InlineClasses)
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testDontTouchSameFreeCompilerArgsInCompilerOptionsGroovy() {
        addLanguageFeature(LanguageFeature.InlineClasses)
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testReplaceLanguageVersionInCompilerOptionsGroovy() {
        changeLanguageVersion("1.9")
    }

    @Test
    fun testReplaceLanguageVersionInCompilerOptionsKts() {
        changeLanguageVersion("2.0")
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testReplaceLanguageVersionInKotlinOptionsGroovy() {
        changeLanguageVersion("2.1")
    }

    @Test
    fun testReplaceLanguageVersionInKotlinOptionsKts() {
        changeLanguageVersion("2.2")
    }

    // Test data of this test is deliberately very old as it demonstrates the behavior of Gradle Configurator with older versions for kotlinOptions.
    @Test
    @TargetVersions("<9.0.0")
    fun testChangeLanguageVersion() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                KotlinWithGradleConfigurator.changeLanguageVersion(importing.testFixture.module, "1.1", null, false)
            }

            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    fun testChangeLanguageVersionGSK() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                KotlinWithGradleConfigurator.changeLanguageVersion(importing.testFixture.module, "1.1", null, false)
            }

            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    @TargetVersions("9.0.0+") // Not launched on CI so far, will be launched when KTIJ-36754 is fixed
    fun testChangeLanguageVersionInCompilerOptionsKts() {
        changeLanguageVersion("2.3")
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testAddLibrary() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            importing.testFixture.project.executeWriteCommand("") {
                KotlinWithGradleConfigurator.addKotlinLibraryToModule(
                    importing.testFixture.module,
                    DependencyScope.COMPILE,
                    object : ExternalLibraryDescriptor("org.jetbrains.kotlin", "kotlin-reflect", "1.0.0", "1.0.0") {
                        override fun getLibraryClassesRoots() = emptyList<String>()
                    })
            }

            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testChangeFeatureSupport() {
        addLanguageFeature(LanguageFeature.InlineClasses)
    }

    // compilerOptions + same option with another value
    @Disabled("KTIJ-38636")
    @Test
    fun testChangeFeatureSupportCompilerOptionsKts() {
        addLanguageFeature(LanguageFeature.InlineClasses)
    }

    @Test
    @TargetVersions("8.2+")
    fun testChangeFeatureSupportCompilerOptionsAssignmentSyntaxKts() {
        addLanguageFeature(LanguageFeature.InlineClasses)
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testChangeFeatureSupportCompilerOptions() {
        addLanguageFeature(LanguageFeature.InlineClasses)
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testChangeFeatureSupportCompilerOptionsAssignmentSyntax() {
        addLanguageFeature(LanguageFeature.InlineClasses)
    }

    // Test data of this test is deliberately very old as it demonstrates the behavior of Gradle Configurator with older versions for kotlinOptions.
    @Test
    @TargetVersions("4.7 <=> 7.6.x")
    fun testChangeFeatureSupportWithXFlag() = testChangeFeatureSupport()

    @Test
    @TargetVersions("<9.0.0")
    fun testDisableFeatureSupport() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                KotlinWithGradleConfigurator.changeFeatureConfiguration(
                    importing.testFixture.module, LanguageFeature.InlineClasses, LanguageFeature.State.DISABLED, false
                )
            }

            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    @TargetVersions("4.7 <=> 7.6.x")
    fun testDisableFeatureSupportWithXFlag() = testDisableFeatureSupport()

    @Test
    @TargetVersions("4.7+")
    fun testDisableFeatureSupportWithXFlagModernKotlinSyntax() = testDisableFeatureSupport()

    @Test
    @TargetVersions("<9.0.0")
    fun testEnableFeatureSupport() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                KotlinWithGradleConfigurator.changeFeatureConfiguration(
                    importing.testFixture.module, LanguageFeature.InlineClasses, LanguageFeature.State.ENABLED, false
                )
            }

            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    @TargetVersions("4.7 <=> 7.6.x")
    @JvmName("testEnableFeatureSupportWithXFlag")
    fun testEnableFeatureSupportWithXFlag() = testEnableFeatureSupport()

    @Test
    @TargetVersions("<9.0.0")
    fun testEnableFeatureSupportToExistentArguments() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                KotlinWithGradleConfigurator.changeFeatureConfiguration(
                    importing.testFixture.module, LanguageFeature.InlineClasses, LanguageFeature.State.ENABLED, false
                )
            }

            kotlinGradle.checkFiles(files)
        }
    }

    @Disabled("KTIJ-38636")
    @Test
    fun testEnableFeatureSupportToExistentArgumentsKts() {
        addLanguageFeature(LanguageFeature.InlineClasses)
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testEnableFeatureSupportToExistentArgumentsCompilerOptions() {
        addLanguageFeature(LanguageFeature.InlineClasses)
    }


    @Disabled("KTIJ-38636")
    @Test
    fun testEnableFeatureSupportToExistentArgumentsCompilerOptionsKts() {
        addLanguageFeature(LanguageFeature.InlineClasses)
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testTurningAddToAddAllInFreeCompilerArgs() {
        addLanguageFeature(LanguageFeature.AdditionalBuiltInsMembers)
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testAddAllToAddAllInFreeCompilerArgs() {
        addLanguageFeature(LanguageFeature.ProhibitAllMultipleDefaultsInheritedFromSupertypes)
    }

    @Disabled("KTIJ-38636")
    @Test
    fun testAddToAddAllInFreeCompilerArgsWhenChangingSomeOption() {
        addLanguageFeature(LanguageFeature.MangleClassMembersReturningInlineClasses, state = LanguageFeature.State.DISABLED)
    }

    @Test
    fun testAddToEmptyAddAllToFreeCompilerArgs() {
        addLanguageFeature(LanguageFeature.AllowEmptyIntersectionsInResultTypeResolver)
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testChangeLanguageVersionInCompilerOptionsGroovy() {
        changeLanguageVersion("1.6")
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testChangeLanguageVersionInCompilerOptionsGroovy2() {
        changeLanguageVersion("1.5")
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testChangeLanguageVersionInKotlinOptionsGroovy() {
        changeLanguageVersion("1.4")
    }


    @Test
    @TargetVersions("<9.0.0")
    fun testEnableFeatureSupportGSKWithoutFoundKotlinVersion() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                KotlinWithGradleConfigurator.changeFeatureConfiguration(
                    importing.testFixture.module, LanguageFeature.InlineClasses, LanguageFeature.State.ENABLED, false
                )
            }

            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    @TargetVersions("<9.0.0")
    fun testEnableNameBasedDestructuringWithoutFoundKotlinVersion() {
        addLanguageFeature(LanguageFeature.NameBasedDestructuring)
    }

    @Test
    @TargetVersions("4.7 <=> 7.6.x")
    fun testEnableFeatureSupportToExistentArgumentsWithXFlag() = testEnableFeatureSupportToExistentArguments()

    @Test
    fun testChangeFeatureSupportGSK() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                KotlinWithGradleConfigurator.changeFeatureConfiguration(
                    importing.testFixture.module, LanguageFeature.InlineClasses, LanguageFeature.State.DISABLED, false
                )
            }

            kotlinGradle.checkFiles(files)
        }
    }

    // Test data of this test is deliberately very old as it demonstrates the behavior of Gradle Configurator with older versions for kotlinOptions.
    @Test
    @TargetVersions("4.7 <=> 7.6.x")
    fun testChangeFeatureSupportGSKWithXFlag() = testChangeFeatureSupportGSK()

    @Test
    fun testDisableFeatureSupportGSK() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                KotlinWithGradleConfigurator.changeFeatureConfiguration(
                    importing.testFixture.module, LanguageFeature.InlineClasses, LanguageFeature.State.DISABLED, false
                )
            }

            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    @TargetVersions("4.7 <=> 7.6.x")
    fun testDisableFeatureSupportGSKWithXFlag() = testDisableFeatureSupportGSK()

    @Test
    fun testEnableFeatureSupportGSK() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runWriteAction {
                KotlinWithGradleConfigurator.changeFeatureConfiguration(
                    importing.testFixture.module, LanguageFeature.InlineClasses, LanguageFeature.State.ENABLED, false
                )
            }

            kotlinGradle.checkFiles(files)
        }
    }

    @Test
    @TargetVersions("4.7 <=> 7.6.x")
    fun testEnableFeatureSupportGSKWithXFlag() = testEnableFeatureSupportGSK()

    @Test
    @TargetVersions("4.7+")
    fun testEnableFeatureSupportGSKWithXFlagModernKotlinSyntax() = testEnableFeatureSupportGSK()

    @Test
    @TargetVersions("4.7 <=> 7.6.x")
    fun testEnableFeatureSupportGSKWithNotInfixVersionCallAndXFlag() = testEnableFeatureSupportGSK()

    @Test
    @TargetVersions("4.7 <=> 7.6.x")
    fun testEnableFeatureSupportGSKWithSpecifyingPluginThroughIdAndXFlag() = testEnableFeatureSupportGSK()

    @Test
    @TargetVersions("7.6.x")
    fun testAddToolchainAndFoojayKts() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("9.1.0+") // Not launched on CI so far, will be launched when KTIJ-36754 is fixed
    fun testAddToolchainAndNewFoojayKts() {
        doTest("2.2.21", listOf("project")) { files ->
            kotlinGradle.checkFiles(files, foojayPropertyMap)
        }
    }

    @Test
    @TargetVersions("7.6.x")
    fun testAddToolchainAndFoojayGroovy() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("9.1.0+") // Not launched on CI so far, will be launched when KTIJ-36754 is fixed
    fun testAddToolchainAndNewFoojayGroovy() {
        doTest("2.2.21", listOf("project")) { files ->
            kotlinGradle.checkFiles(files, foojayPropertyMap)
        }
    }

    @Test
    @TargetVersions("7.6.x")
    fun testDontAddFoojayIfItsAlreadyAddedKts() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6.x")
    fun testDontAddFoojayIfItsAlreadyAddedGroovy() {
        runJvmToolchainTest()
    }

    @Test
    @TargetVersions("7.6.x")
    fun testDontAddToolchainIfJvmTargetCompatibilityIs6() {
        runJvmToolchainTest()
    }

}
