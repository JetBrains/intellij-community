// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeInsight.gradle.configuration

import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.vfs.writeText
import com.intellij.psi.PsiFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinGradleImportingTestFixture
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinPluginVersionParam
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.MultiplePluginVersionsSource
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.kotlinGradleImportingFixture
import org.jetbrains.kotlin.idea.gradleCodeInsightCommon.GradleBuildScriptSupport
import org.jetbrains.kotlin.idea.gradleCodeInsightCommon.getBuildScriptPsiFile
import org.jetbrains.kotlin.idea.gradleCodeInsightCommon.getTopLevelBuildScriptPsiFile
import org.jetbrains.kotlin.tooling.core.toKotlinVersion
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = KotlinGradleImportingTestFixture.KOTLIN_AND_GRADLE_PARAMETERS_NAME, quoteTextArguments = false)
@MultiplePluginVersionsSource
class GetKotlinVersionTest(gradleVersion: String, kotlinPluginVersionParam: KotlinPluginVersionParam) {

    private val kotlinGradle by kotlinGradleImportingFixture(gradleVersion, kotlinPluginVersionParam)
    private val importing get() = kotlinGradle.importing
    private val kotlinPluginVersion get() = kotlinGradle.kotlinPluginVersion

    @Test
    @TargetVersions("7.6.3+")
    fun testVersionInBuildGradleScript() {
        runInEdtAndWait {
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
        }

        kotlinGradle.importProject(true)

        assertKotlinPluginVersion(kotlinPluginVersion.version.toKotlinVersion(), getTopLevelBuildScriptPsiFile())
    }

    @Test
    @TargetVersions("7.6.3+")
    fun testSpecificKotlinVersionInBuildGradleScript() {
        runInEdtAndWait {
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
                    kotlin("jvm") version "2.3.0"
                }
                
                repositories {
                    ${kotlinGradle.repositories(true)} 
                }
                """.trimIndent()
                )
            }
        }

        kotlinGradle.importProject(true)

        assertKotlinPluginVersion(KotlinVersion(2, 3, 0), getTopLevelBuildScriptPsiFile())
    }

    @Test
    @TargetVersions("7.6.3+")
    fun testVersionInSettingsGradle() {
        runInEdtAndWait {
            ApplicationManager.getApplication().runWriteAction {
                importing.createProjectSubFile("settings.gradle.kts").writeText(
                    """
                pluginManagement {
                    plugins {
                        kotlin("jvm") version "$kotlinPluginVersion"
                    }
                    repositories {
                        ${kotlinGradle.repositories(true)}
                    }
                }
                """.trimIndent()
                )


                importing.createProjectSubFile("build.gradle.kts").writeText(
                    """
                plugins {
                    id("java")
                    kotlin("jvm")
                }
                
                repositories {
                    ${kotlinGradle.repositories(true)} 
                }
                """.trimIndent()
                )
            }
        }

        kotlinGradle.importProject(true)

        assertKotlinPluginVersion(kotlinPluginVersion.version.toKotlinVersion(), getTopLevelBuildScriptPsiFile())
    }

    private fun getTopLevelBuildScriptPsiFile(): PsiFile {
        val topLevelBuildScriptPsiFile = runReadActionBlocking {
            importing.project.getTopLevelBuildScriptPsiFile()
        }
        assertNotNull(topLevelBuildScriptPsiFile)
        return topLevelBuildScriptPsiFile!!
    }

    private fun assertKotlinPluginVersion(kotlinPluginVersion: KotlinVersion, buildScriptFile: PsiFile) {
        ApplicationManager.getApplication().runReadAction {
            val buildScriptManipulator = GradleBuildScriptSupport.getManipulator(buildScriptFile)
            val kotlinVersionFromManipulator = buildScriptManipulator.getKotlinVersion()

            assertEquals(kotlinPluginVersion, kotlinVersionFromManipulator?.kotlinVersion)
        }
    }

    @Test
    @TargetVersions("7.6.3+")
    fun testVersionInSubmodules() {
        runInEdtAndWait {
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
                    kotlin("multiplatform") version "2.1.0"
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
        }
        kotlinGradle.importProject(true)
        runInEdtAndWait {
            listOf("project", "project.jvmMain", "project.jvmTest", "project.linuxX64Main", "project.linuxX64Test").forEach { moduleName ->
                val module = importing.getModule(moduleName)
                val buildScriptFile = module.getBuildScriptPsiFile()
                assertNotNull(buildScriptFile)
                assertKotlinPluginVersion(KotlinVersion(2, 1, 0), buildScriptFile!!)
            }
        }
    }

}