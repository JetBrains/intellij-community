// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.gradle

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.openapi.module.ModuleManager
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.gradle.multiplatformTests.testProperties.SimpleProperties
import org.jetbrains.kotlin.idea.base.externalSystem.KotlinBuildSystemFacade
import org.jetbrains.kotlin.idea.codeInsight.gradle.KotlinGradlePluginVersions
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.kotlinGradleImportingFixture
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

abstract class KotlinGradleBuildSystemFacadeTest(gradleVersion: String) {

    protected abstract fun testDataDirName(): String

    protected val kotlinGradle by kotlinGradleImportingFixture(gradleVersion) { it.testDataDirName = testDataDirName() }
    protected val importing get() = kotlinGradle.importing

    /*
    Running tests against a fixed version of Gradle, expecting latest Kotlin Gradle plugin
    Testing projects from 'multiplatform/smoke'
     */
    @TestApplication
    @ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
    @GradleImportingVersionsSource("8.8")
    class MultiplatformSmoke(gradleVersion: String) : KotlinGradleBuildSystemFacadeTest(gradleVersion) {
        override fun testDataDirName(): String = "multiplatform/smoke"

        @Test
        fun testJvmAndNative() {
            kotlinGradle.configureByFiles(
                SimpleProperties(importing.currentGradleVersion, KotlinGradlePluginVersions.latestPinned) +
                        ("kgp_version" to KotlinGradlePluginVersions.latestPinned.toString())
            )

            importing.importProject()

            /* Check 'jvmMain' */
            run {
                val jvmMain = ModuleManager.getInstance(importing.project).findModuleByName("project.jvmMain")
                    ?: kotlin.test.fail("Missing module jvmMain")

                val jvmMainSourceSet = KotlinBuildSystemFacade.getInstance().findSourceSet(jvmMain)
                    ?: kotlin.test.fail("Could not find Source Set: jvmMain")

                kotlin.test.assertEquals("jvmMain", jvmMainSourceSet.name)

                val jvmMainSourceDirectories = jvmMainSourceSet.sourceDirectories.filter { sourceDirectory ->
                    sourceDirectory == importing.projectRoot.toNioPath().resolve("src/jvmMain/kotlin")
                }

                if (jvmMainSourceDirectories.isEmpty()) {
                    kotlin.test.fail(
                        "Expected 'src/jvmMain/kotlin' to be present in jvmMainSourceDirectories. " +
                                "Found: $jvmMainSourceDirectories"
                    )
                }

                if (jvmMainSourceDirectories.size > 1) {
                    kotlin.test.fail(
                        "Expected 'src/jvmMain/kotlin' to be present only once in jvmMainSourceDirectories. " +
                                "Found: $jvmMainSourceDirectories"
                    )
                }
            }

            /* Check 'nativeMain' */
            run {
                val nativeMain = ModuleManager.getInstance(importing.project).findModuleByName("project.nativeMain")
                    ?: kotlin.test.fail("Missing module nativeMain")

                val nativeMainSourceSet = KotlinBuildSystemFacade.getInstance().findSourceSet(nativeMain)
                    ?: kotlin.test.fail("Could not find Source Set: nativeMain")

                kotlin.test.assertEquals("nativeMain", nativeMainSourceSet.name)

                val nativeMainSourceDirectories = nativeMainSourceSet.sourceDirectories.filter { sourceDirectory ->
                    sourceDirectory == importing.projectRoot.toNioPath().resolve("src/nativeMain/kotlin")
                }

                if (nativeMainSourceDirectories.isEmpty()) {
                    kotlin.test.fail(
                        "Expected 'src/nativeMain/kotlin' to be present in nativeMainSourceDirectories. " +
                                "Found: $nativeMainSourceDirectories"
                    )
                }

                if (nativeMainSourceDirectories.size > 1) {
                    kotlin.test.fail(
                        "Expected 'src/nativeMain/kotlin' to be present only once in nativeMainSourceDirectories. " +
                                "Found: $nativeMainSourceDirectories"
                    )
                }
            }
        }
    }
}

