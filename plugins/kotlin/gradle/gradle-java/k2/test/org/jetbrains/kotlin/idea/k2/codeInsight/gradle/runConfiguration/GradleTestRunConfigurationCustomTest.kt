// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeInsight.gradle.runConfiguration

import com.intellij.execution.actions.ConfigurationFromContextImpl
import com.intellij.execution.junit.AllInPackageConfigurationProducer
import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinGradleImportingVersionsSource
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.kotlinGradleImportingFixture
import org.jetbrains.kotlin.idea.gradleJava.run.KotlinJvmTestClassGradleConfigurationProducer
import org.jetbrains.kotlin.idea.gradleJava.run.KotlinJvmTestMethodGradleConfigurationProducer
import org.jetbrains.kotlin.idea.gradleJava.testing.KotlinAllInPackageGradleConfigurationProducer
import org.jetbrains.kotlin.idea.k2.codeInsight.gradle.textWithoutTags
import org.jetbrains.kotlin.idea.run.getConfiguration
import org.jetbrains.kotlin.idea.run.getConfigurations
import org.jetbrains.plugins.gradle.execution.test.runner.TestClassGradleConfigurationProducer
import org.jetbrains.plugins.gradle.execution.test.runner.TestMethodGradleConfigurationProducer
import org.jetbrains.plugins.gradle.settings.TestRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import java.util.function.UnaryOperator

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@KotlinGradleImportingVersionsSource
class GradleTestRunConfigurationCustomTest16(gradleVersion: String) {

    private val kotlinGradle by kotlinGradleImportingFixture(gradleVersion) {
        it.testDataDirName = "multiplatform/testRunConfigurations"
        it.clearTextFromMarkup = UnaryOperator { text -> textWithoutTags(text) }
    }
    private val importing get() = kotlinGradle.importing

    @Test
    @TargetVersions("4.7+")
    fun testPreferredConfigurations() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runReadActionBlocking {
                val javaFile = files.first { it.name == "MyTest.java" }
                val kotlinFile = files.first { it.name == "MyKotlinTest.kt" }

                val javaClassConfiguration = getConfiguration(javaFile, importing.project, "MyTest")
                assert(javaClassConfiguration.isProducedBy(TestClassGradleConfigurationProducer::class.java))
                assert(javaClassConfiguration.configuration.name == "MyTest")

                val javaMethodConfiguration = getConfiguration(javaFile, importing.project, "testA")
                assert(javaMethodConfiguration.isProducedBy(TestMethodGradleConfigurationProducer::class.java))
                assert(javaMethodConfiguration.configuration.name == "MyTest.testA")

                val kotlinClassConfiguration = getConfiguration(kotlinFile, importing.project, "MyKotlinTest")
                assert(kotlinClassConfiguration.isProducedBy(KotlinJvmTestClassGradleConfigurationProducer::class.java))
                assert(kotlinClassConfiguration.configuration.name == "MyKotlinTest")

                val kotlinFunctionConfiguration = getConfiguration(kotlinFile, importing.project, "testA")
                assert(kotlinFunctionConfiguration.isProducedBy(KotlinJvmTestMethodGradleConfigurationProducer::class.java))
                assert(kotlinFunctionConfiguration.configuration.name == "MyKotlinTest.testA")
            }
        }
    }

    @Test
    @TargetVersions("4.7+")
    fun testAllInPackageWithImplicitPackagePrefix() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runReadActionBlocking {
                val kotlinFile = files.first { it.name == "MyKotlinTest.kt" }
                val kotlinPackageConfiguration = getConfiguration(kotlinFile.parent, importing.project, "")
                assertEquals("Tests in 'my.company.pkg'", kotlinPackageConfiguration.configuration.name)
                assertTrue(kotlinPackageConfiguration.isProducedBy(KotlinAllInPackageGradleConfigurationProducer::class.java))
            }
        }
    }

    @Test
    @TargetVersions("7.6+")
    fun testAllInPackageWithChoosePerTest() {
        val files = kotlinGradle.importProjectFromTestData()

        runInEdtAndWait {
            runReadActionBlocking {
                importing.currentExternalProjectSettings.testRunner = TestRunner.CHOOSE_PER_TEST

                val kotlinFile = files.first { it.name == "MyKotlinTest.kt" }
                val kotlinPackageConfigurations = getConfigurations(kotlinFile.parent, importing.project, "")
                val expectedConfigurations = arrayOf(
                    "pkg in project.test" to AllInPackageConfigurationProducer::class.java,
                    "Tests in 'pkg'" to KotlinAllInPackageGradleConfigurationProducer::class.java
                )
                val diff = buildString {
                    appendLine("EXPECTED (${expectedConfigurations.size})")
                    expectedConfigurations.forEachIndexed { index, (name, klass) ->
                        appendLine("[$index] name='$name', producerClass='${klass.name}'")
                    }
                    appendLine("ACTUAL (${kotlinPackageConfigurations.size})")
                    kotlinPackageConfigurations.forEachIndexed { index, configFromContext ->
                        val producerClassName =
                            ((configFromContext as? ConfigurationFromContextImpl)?.configurationProducer
                                ?: configFromContext).javaClass.name

                        appendLine(
                            "[$index] name='${configFromContext.configuration.name}', " +
                                    "configurationClass='${configFromContext.javaClass.name}', " +
                                    "producerClass='$producerClassName'"
                        )
                    }
                }
                assertEquals(expectedConfigurations.size, kotlinPackageConfigurations.size, diff)
                assertEquals("pkg in project.test", kotlinPackageConfigurations[0].configuration.name)
                assertEquals("Tests in 'pkg'", kotlinPackageConfigurations[1].configuration.name)

                for ((index, pair) in expectedConfigurations.withIndex()) {
                    val configuration = kotlinPackageConfigurations[index].configuration
                    assertEquals(pair.first, configuration.name)

                    val producerClassName =
                        ((configuration as? ConfigurationFromContextImpl)?.configurationProducer ?: configuration).javaClass.name
                    val klass = pair.second
                    assertTrue(
                        kotlinPackageConfigurations[index].isProducedBy(klass),
                        "expected producer[$index] ${klass.javaClass.name}, actual $producerClassName"
                    )
                }
            }
        }
    }
}
