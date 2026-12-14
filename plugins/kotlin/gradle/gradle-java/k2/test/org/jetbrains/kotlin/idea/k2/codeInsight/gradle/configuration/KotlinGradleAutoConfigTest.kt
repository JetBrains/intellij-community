// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeInsight.gradle.configuration

import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndGet
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinGradleImportingVersionsSource
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.kotlinGradleImportingFixture
import org.jetbrains.kotlin.idea.compiler.configuration.IdeKotlinVersion
import org.jetbrains.kotlin.idea.configuration.AutoConfigurationSettings
import org.jetbrains.kotlin.idea.configuration.KotlinProjectConfigurator
import org.jetbrains.kotlin.idea.gradleJava.configuration.KotlinGradleModuleConfigurator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@KotlinGradleImportingVersionsSource
class KotlinGradleAutoConfigTest(gradleVersion: String) {

    private val kotlinGradle by kotlinGradleImportingFixture(gradleVersion) { it.testDataDirName = "kotlinAutoConfig" }
    private val importing get() = kotlinGradle.importing

    private fun findGradleModuleConfigurator(): KotlinGradleModuleConfigurator {
        return KotlinProjectConfigurator.EP_NAME.findExtensionOrFail(KotlinGradleModuleConfigurator::class.java)
    }


    private fun testConfigure(moduleName: String, expectedSuccess: Boolean): AutoConfigurationSettings? {
        return runInEdtAndGet {
            val registryValue = Registry.get("kotlin.configuration.gradle.autoConfig.enabled")
            val oldValue = registryValue.asBoolean()
            registryValue.setValue(true, importing.testRootDisposable)
            try {
                val module = runReadActionBlocking {
                    ModuleManager.getInstance(importing.project).findModuleByName(moduleName)!!
                }

                val settings = runBlocking { findGradleModuleConfigurator().calculateAutoConfigSettings(module) }
                if (expectedSuccess) {
                    assertEquals(module, settings?.module)
                } else {
                    assertNull(settings)
                }
                settings
            } finally {
                registryValue.setValue(oldValue)
            }
        }
    }

    private fun testConfigure(moduleName: String, expectedResult: IdeKotlinVersion?) {
        val autoConfigStatus = testConfigure(moduleName, expectedResult != null)
        assertEquals(expectedResult, autoConfigStatus?.kotlinVersion)
    }

    @Test
    @TargetVersions("7.6.x")
    fun testSingleModule() {
        kotlinGradle.importProjectFromTestData()
        val settings = testConfigure("project", true)
        assertNotNull(settings)
        // Should always be the latest version, but we actually only care that some version is chosen
        assertTrue(settings!!.kotlinVersion.compare("2.3.20") > 0)
    }

    @Test
    @TargetVersions("7.6.x")
    fun testKotlinAlreadyConfigured() {
        kotlinGradle.importProjectFromTestData()
        testConfigure("project", null)
    }

    @Test
    @TargetVersions("7.6.x")
    fun testUnsupportedJvmTarget() {
        kotlinGradle.importProjectFromTestData()
        testConfigure("project", null)
    }

    @Test
    @TargetVersions("7.6.x")
    fun testInheritedKotlin() {
        kotlinGradle.importProjectFromTestData()
        testConfigure("project.submodule", IdeKotlinVersion.get("2.3.20"))
    }

    @Test
    @TargetVersions("7.6.x")
    fun testInheritedKotlinIncompatibleGradle() {
        kotlinGradle.importProjectFromTestData()
        testConfigure("project.submodule", null)
    }

    @Test
    @TargetVersions("7.6.x")
    fun testSubmoduleKotlin() {
        kotlinGradle.importProjectFromTestData()
        testConfigure("project", IdeKotlinVersion.get("2.2.20"))
    }

    @Test
    @TargetVersions("7.6.x")
    fun testMultipleSubmodulesKotlin() {
        kotlinGradle.importProjectFromTestData()
        testConfigure("project", IdeKotlinVersion.get("2.3.20"))
    }

    @Test
    @TargetVersions("7.6.x")
    fun testMultipleSubmodulesKotlinDeepConflict() {
        kotlinGradle.importProjectFromTestData()
        testConfigure("project", null)
    }

    @Test
    @TargetVersions("7.6.x")
    fun testMultipleSubmodulesKotlinDeepConflict2() {
        kotlinGradle.importProjectFromTestData()
        testConfigure("project", null)
    }

    @Test
    @TargetVersions("7.6.x")
    fun testMultipleSubmodulesKotlinConflict() {
        kotlinGradle.importProjectFromTestData()
        testConfigure("project", null)
    }

    @Test
    @TargetVersions("7.6.x")
    fun testLibrary() {
        kotlinGradle.importProjectFromTestData()
        testConfigure("project", null)
    }

    @Test
    @TargetVersions("7.6.x")
    fun testLibrarySubmodule() {
        kotlinGradle.importProjectFromTestData()
        val settings = testConfigure("project.submodule", true)
        assertNotNull(settings)
        // Should always be the latest version, but we actually only care that some version is chosen
        assertTrue(settings!!.kotlinVersion.compare("2.3.20") > 0)
    }

    @Test
    @TargetVersions("7.6.x")
    fun testSiblingKotlinModule() {
        kotlinGradle.importProjectFromTestData()
        testConfigure("project.submoduleB", IdeKotlinVersion.get("2.3.0"))
    }

    @Test
    @TargetVersions("7.6.x")
    fun testSiblingAndParentKotlinModule() {
        kotlinGradle.importProjectFromTestData()
        testConfigure("project.submoduleB", IdeKotlinVersion.get("2.3.0"))
    }

    @Test
    @TargetVersions("7.6.x")
    fun testPreventBuildSrc() {
        kotlinGradle.importProjectFromTestData()
        testConfigure("project", null)
    }
}