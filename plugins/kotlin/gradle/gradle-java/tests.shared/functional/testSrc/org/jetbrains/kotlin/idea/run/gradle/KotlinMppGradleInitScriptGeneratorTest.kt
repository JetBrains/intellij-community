// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.run.gradle

import com.intellij.gradle.testFramework.GradleTestVersions
import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.importing.GradleImportingFixtureOptions
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.openapi.project.modules
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.codeInsight.gradle.GradleKotlinTestUtils.listRepositories
import org.jetbrains.kotlin.idea.codeInsight.gradle.KotlinGradlePluginVersions
import org.jetbrains.plugins.gradle.execution.build.GradleInitScriptGenerator
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import java.util.function.Predicate

private val PLUGIN_VERSION = KotlinGradlePluginVersions.V_2_4_0.toString()

@TestApplication
@ParameterizedClass(name = "with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource(GradleTestVersions.BASE_GRADLE_VERSION)
class KotlinMppGradleInitScriptGeneratorTest(gradleVersion: String) {

    private val importing by gradleImportingFixture(gradleVersion) {
        it.assumeGradleVersion = GradleImportingFixtureOptions.NO_VERSION_CHECK
        it.isWarningsAllowed = Predicate { true }
    }

    @BeforeEach
    fun setUp() {
        generateAndImportMppProject()
    }

    @Test
    fun testInitScriptGenerator() {
        val module = importing.project.modules.find { it.name == "project.jvmMain" }
        assertNotNull(module)
        val scriptGenerator = GradleInitScriptGenerator.findGenerator(module!!)
        assertNotNull(scriptGenerator)
    }

    private fun generateAndImportMppProject() {
        importing.createSettingsFile {
            setProjectName("project")
        }

        importing.createBuildFile {
            withPlugin("org.jetbrains.kotlin.multiplatform", PLUGIN_VERSION)
            withPrefix {
                code(
                    """
                repositories {
                    ${listRepositories(false, importing.gradleVersion)}                    
                }
                """.trimIndent()
                )
            }

            withPostfix {
                code(
                    """
                kotlin {
                    jvm {
                        compilations.all {
                            kotlinOptions.jvmTarget = '17'
                        }
                        testRuns["test"].executionTask.configure {
                            useJUnitPlatform()
                        }
                    }
                    
                    sourceSets {
                        commonMain { }
                        commonTest {
                            dependencies {
                                implementation kotlin('test')
                            }
                        }
                        jvmMain { }
                        jvmTest { }
                    }
                }
            """.trimIndent()
                )
            }
        }

        importing.importProject()
        importing.assertModulesContains(
            "project.jvmMain",
            "project.jvmTest",
            "project.commonMain",
            "project.commonTest"
        )
    }
}