// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.testFramework.annotations

import com.intellij.gradle.testFramework.annotations.processors.GradleImportingVersionsArgumentsProcessor
import org.junit.jupiter.params.provider.ArgumentsSource

/**
 * Gives the Gradle versions of a `@ParameterizedClass` that uses
 * [com.intellij.gradle.testFramework.importing.gradleImportingFixture].
 * The argument is the Gradle version as a [String].
 *
 * Without [value], the versions are [com.intellij.gradle.testFramework.GradleImportingTestVersions.supportedGradleVersions].
 * They follow the `gradle.versions.to.run` system property, as the JUnit 4 `GradleImportingTestCase.data()` did.
 * With [value], the versions are this fixed list.
 * A positive [last] keeps only the last [last] versions of the list.
 *
 * The source does not filter by [TargetVersions].
 * The importing fixture aborts a test with a version that does not match, so the run reports it as skipped.
 *
 * ```
 * @TestApplication
 * @ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
 * @GradleImportingVersionsSource
 * class MyImportingTest(gradleVersion: String) {
 *   private val importing by gradleImportingFixture(gradleVersion)
 * }
 * ```
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.ANNOTATION_CLASS)
@Retention(AnnotationRetention.RUNTIME)
@ArgumentsSource(GradleImportingVersionsArgumentsProcessor::class)
annotation class GradleImportingVersionsSource(vararg val value: String = [], val last: Int = 0)
