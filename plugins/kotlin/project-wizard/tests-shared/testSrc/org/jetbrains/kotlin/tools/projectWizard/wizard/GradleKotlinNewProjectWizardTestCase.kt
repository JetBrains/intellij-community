// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.tools.projectWizard.wizard

import com.intellij.gradle.testFramework.projectInfo.GradleModuleInfoBuilder
import com.intellij.gradle.testFramework.projectInfo.GradleProjectInfoBuilder
import com.intellij.gradle.testFramework.projectInfo.buildFile
import com.intellij.gradle.testFramework.projectInfo.settingsFile
import com.intellij.ide.projectWizard.NewProjectWizardConstants.BuildSystem.GRADLE
import com.intellij.ide.wizard.NewProjectWizardBaseData.Companion.baseData
import com.intellij.ide.wizard.NewProjectWizardStep
import com.intellij.openapi.Disposable
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.toCanonicalPath
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.testFramework.common.runAll
import org.jetbrains.kotlin.idea.framework.KotlinSdkType
import org.jetbrains.kotlin.tools.projectWizard.BuildSystemKotlinNewProjectWizardData.Companion.kotlinBuildSystemData
import org.jetbrains.kotlin.tools.projectWizard.gradle.GradleKotlinNewProjectWizardData.Companion.kotlinGradleData
import org.jetbrains.plugins.gradle.frameworkSupport.GradleDsl
import org.jetbrains.plugins.gradle.frameworkSupport.settingsScript.GradleSettingScriptBuilder
import org.jetbrains.plugins.gradle.service.execution.gradleUserHomeDir
import org.jetbrains.plugins.gradle.setup.GradleNewProjectWizardTestCase
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.BeforeEach
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText

abstract class GradleKotlinNewProjectWizardTestCase : GradleNewProjectWizardTestCase() {

    protected lateinit var parentDisposable: Disposable

    @BeforeEach
    open fun setUp() {
        parentDisposable = Disposer.newDisposable()
        val gradleUserHome = gradleUserHomeDir(testPath.getEelDescriptor()).createDirectories()
        VfsRootAccess.allowRootAccess(parentDisposable, gradleUserHome.toString(), gradleUserHome.toRealPath().toString())
    }

    @AfterEach
    open fun tearDown() {
        runAll(
            { KotlinSdkType.removeKotlinSdkInTests() },
            { Disposer.dispose(parentDisposable) }
        )
    }

    val Project.projectPath: String get() = basePath!!
    val Project.projectRoot: Path get() = Path.of(projectPath)

    fun NewProjectWizardStep.setGradleWizardData(
        name: String,
        path: String = name,
        gradleDsl: GradleDsl = GradleDsl.GROOVY,
        addSampleCode: Boolean = false,
        generateMultipleModules: Boolean = false,
        parentData: ProjectData? = null,
        groupId: String = "org.example",
        artifactId: String = name,
        version: String = "1.0-SNAPSHOT",
    ) {
        baseData!!.name = name
        baseData!!.path = testPath.resolve(path).normalize().parent.toCanonicalPath()
        kotlinBuildSystemData!!.buildSystem = GRADLE
        kotlinGradleData!!.gradleDsl = gradleDsl
        kotlinGradleData!!.addSampleCode = addSampleCode
        kotlinGradleData!!.generateMultipleModules = generateMultipleModules
        kotlinGradleData!!.parentData = parentData
        kotlinGradleData!!.groupId = groupId
        kotlinGradleData!!.artifactId = artifactId
        kotlinGradleData!!.version = version
    }

    fun GradleModuleInfoBuilder.simpleKotlinSettingsFile(configure: GradleSettingScriptBuilder<*>.() -> Unit = {}) {
        settingsFile {
            withFoojayPlugin()
            setProjectName(name)
            configure()
        }
    }

    fun GradleProjectInfoBuilder.simpleKotlinRootModuleInfo(): Unit =
        rootModuleInfo { configureSimpleKotlinModuleInfo() }

    private val defaultKotlinVersion = "2.5.0"

    fun GradleProjectInfoBuilder.simpleKotlinModuleInfo(
        ideName: String,
        relativePath: String,
        gradleDsl: GradleDsl? = null,
        kotlinJvmPluginVersion: String? = defaultKotlinVersion
    ): Unit =
        moduleInfo(ideName, relativePath, gradleDsl) { configureSimpleKotlinModuleInfo(kotlinJvmPluginVersion) }

    private fun GradleModuleInfoBuilder.configureSimpleKotlinModuleInfo(kotlinJvmPluginVersion: String? = defaultKotlinVersion) {
        sourceSetInfo("main")
        sourceSetInfo("test")
        buildFile {
            addGroup(groupId)
            addVersion(version)
            withKotlinJvmPlugin(kotlinJvmPluginVersion)
            withKotlinTest()
            withKotlinJvmToolchain(gradleJvmInfo.version.feature)
        }
    }

    fun getMainFileContent(modulePath: String): String {
        val path = testPath.resolve(modulePath).resolve("src/main/kotlin/Main.kt")
        Assertions.assertTrue(path.exists()) {
            "Could not find Build file at $path"
        }
        return path.readText()
    }
}