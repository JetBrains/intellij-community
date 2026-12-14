// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeInsight.gradle

import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.vfs.writeText
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinGradleImportingTestFixture
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinPluginVersionParam
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.MultiplePluginVersionsSource
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.kotlinGradleImportingFixture
import org.jetbrains.kotlin.idea.gradleJava.kotlinGradlePluginVersion
import org.jetbrains.kotlin.idea.gradleTooling.toKotlinToolingVersion
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = KotlinGradleImportingTestFixture.KOTLIN_AND_GRADLE_PARAMETERS_NAME, quoteTextArguments = false)
@MultiplePluginVersionsSource
class KotlinGradlePluginVersionImportTest(gradleVersion: String, kotlinPluginVersionParam: KotlinPluginVersionParam) {

    private val kotlinGradle by kotlinGradleImportingFixture(gradleVersion, kotlinPluginVersionParam)
    private val importing get() = kotlinGradle.importing
    private val kotlinPluginVersion get() = kotlinGradle.kotlinPluginVersion

    @Test
    @TargetVersions("7.6+")
    fun testJvm() {
        ApplicationManager.getApplication().runWriteAction {
            importing.createProjectSubFile("settings.gradle.kts").writeText(
                """
                pluginManagement {
                    repositories {
                        ${kotlinGradle.repositories(true)}
                    }
                }
                """.trimIndent()
            )


            importing.createProjectSubFile("build.gradle.kts").writeText(
                """
                plugins {
                    kotlin("jvm") version "$kotlinPluginVersion"
                }
                
                repositories {
                    ${kotlinGradle.repositories(true)}
                }
                """.trimIndent()
            )
        }

        kotlinGradle.importProject(true)
        assertEquals(kotlinPluginVersion.version, importing.getModule("project.main").kotlinGradlePluginVersion?.toKotlinToolingVersion())
    }

    @Test
    @TargetVersions("7.6+")
    fun testKmp() {
        ApplicationManager.getApplication().runWriteAction {
            importing.createProjectSubFile("settings.gradle.kts").writeText(
                """
                pluginManagement {
                    repositories {
                        ${kotlinGradle.repositories(true)}
                    }
                }
                """.trimIndent()
            )


            importing.createProjectSubFile("build.gradle.kts").writeText(
                """
                plugins {
                    kotlin("multiplatform") version "$kotlinPluginVersion"
                }
                
                repositories {
                    ${kotlinGradle.repositories(true)}
                }
                
                kotlin {
                    jvm()
                    linuxX64()
                }
                """.trimIndent()
            )
        }
        kotlinGradle.importProject(true)

        listOf("project", "project.jvmMain", "project.jvmTest", "project.linuxX64Main", "project.linuxX64Test").forEach { moduleName ->
            assertEquals(
                kotlinPluginVersion.version, importing.getModule(moduleName).kotlinGradlePluginVersion?.toKotlinToolingVersion(),
                "Expected $kotlinPluginVersion for module $moduleName, got ${importing.getModule(moduleName).kotlinGradlePluginVersion}")
        }
    }
}