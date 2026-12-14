// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures

import com.intellij.testFramework.UsefulTestCase.IS_UNDER_SAFE_PUSH
import org.jetbrains.kotlin.idea.codeInsight.gradle.KotlinGradleImportingTestCase
import org.jetbrains.kotlin.idea.codeInsight.gradle.KotlinGradlePluginVersions
import org.jetbrains.kotlin.idea.codeInsight.gradle.KotlinGradlePluginVersions.V_1_7_21
import org.jetbrains.kotlin.idea.codeInsight.gradle.KotlinGradlePluginVersions.V_1_8_22
import org.jetbrains.kotlin.tooling.core.KotlinToolingVersion
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.ArgumentsProvider
import org.junit.jupiter.params.provider.ArgumentsSource
import org.junit.jupiter.params.support.ParameterDeclarations
import java.util.stream.Stream

/**
 * The Kotlin Gradle plugin version of one run of a test with [kotlinGradleImportingFixture].
 * The string form is [name]. The run name uses it, for example `Gradle-8.14.4, KotlinGradlePlugin-2.4`.
 */
data class KotlinPluginVersionParam(
    val version: KotlinToolingVersion,
    val name: String = version.toString(),
) {
    override fun toString(): String = name
}

/**
 * Gives the Gradle versions of the JUnit 4 `KotlinGradleImportingTestCase.data()` to a `@ParameterizedClass`.
 * The argument is the Gradle version as a [String].
 *
 * ```
 * @TestApplication
 * @ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
 * @KotlinGradleImportingVersionsSource
 * class MyTest(gradleVersion: String) {
 *     private val kotlinGradle by kotlinGradleImportingFixture(gradleVersion)
 * }
 * ```
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.ANNOTATION_CLASS)
@Retention(AnnotationRetention.RUNTIME)
@ArgumentsSource(KotlinGradleImportingVersionsArgumentsProvider::class)
annotation class KotlinGradleImportingVersionsSource

class KotlinGradleImportingVersionsArgumentsProvider : ArgumentsProvider {
    override fun provideArguments(parameters: ParameterDeclarations, context: ExtensionContext): Stream<out Arguments> {
        return KotlinGradleImportingTestCase.data().stream().map { Arguments.of(it[0] as String) }
    }
}

/**
 * Gives the (Gradle version, Kotlin Gradle plugin version) pairs of [MultiplePluginVersionsArgumentsProvider.versions]
 * to a `@ParameterizedClass`. The arguments are the Gradle version as a [String] and a [KotlinPluginVersionParam].
 *
 * ```
 * @TestApplication
 * @ParameterizedClass(name = KotlinGradleImportingTestFixture.KOTLIN_AND_GRADLE_PARAMETERS_NAME, quoteTextArguments = false)
 * @MultiplePluginVersionsSource
 * class MyTest(gradleVersion: String, kotlinPluginVersion: KotlinPluginVersionParam) {
 *     private val kotlinGradle by kotlinGradleImportingFixture(gradleVersion, kotlinPluginVersion)
 * }
 * ```
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.ANNOTATION_CLASS)
@Retention(AnnotationRetention.RUNTIME)
@ArgumentsSource(MultiplePluginVersionsArgumentsProvider::class)
annotation class MultiplePluginVersionsSource

class MultiplePluginVersionsArgumentsProvider : ArgumentsProvider {
    override fun provideArguments(parameters: ParameterDeclarations, context: ExtensionContext): Stream<out Arguments> {
        return versions().stream().map { (gradleVersion, kotlinPluginVersion) -> Arguments.of(gradleVersion, kotlinPluginVersion) }
    }

    companion object {
        /**
         * Gives the (Gradle version, Kotlin Gradle plugin version) pairs of [MultiplePluginVersionsSource].
         * Under Safe Push, it gives only the pairs with the latest pinned Kotlin Gradle plugin.
         */
        @JvmStatic
        fun versions(): List<Pair<String, KotlinPluginVersionParam>> {
            val parameters = mutableListOf<Pair<String, KotlinPluginVersionParam>>()

            fun addVersions(
                gradleVersion: String, kotlinVersion: KotlinToolingVersion, kotlinVersionName: String = kotlinVersion.toString()
            ) = parameters.add(gradleVersion to KotlinPluginVersionParam(kotlinVersion, kotlinVersionName))

            if (!IS_UNDER_SAFE_PUSH) {
                addVersions("7.4.2", V_1_7_21)
                addVersions("7.6", V_1_8_22)
            }

            val kgpVersion = KotlinGradlePluginVersions.latestPinned
            addVersions(
                "7.6.3", kgpVersion,
                "${kgpVersion.major}.${kgpVersion.minor}"
            )

            addVersions(
                "8.14.4", kgpVersion,
                "${kgpVersion.major}.${kgpVersion.minor}"
            )

            return parameters
        }
    }
}

/**
 * Marks a test that imports an Android project.
 * [kotlinGradleImportingFixture] aborts the test below Gradle 8.2 and adds the Android Gradle plugin properties to
 * [KotlinGradleImportingTestFixture.defaultProperties].
 * Put it on the test method or on the test class.
 */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class AndroidImportingTest
