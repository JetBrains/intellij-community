// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.gradle.multiplatformTests.junit5

import org.gradle.util.GradleVersion
import org.jetbrains.kotlin.gradle.multiplatformTests.TestVersion
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpVersionPreset.BOOTSTRAP
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpVersionPreset.LATEST_STABLE_AGP
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpVersionPreset.MIN
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpVersionPreset.STABLE
import org.jetbrains.kotlin.gradle.multiplatformTests.resolveFromEnvironment
import org.jetbrains.kotlin.gradle.multiplatformTests.testProperties.AndroidGradlePluginVersionTestsProperty
import org.jetbrains.kotlin.gradle.multiplatformTests.testProperties.GradleVersionTestsProperty
import org.jetbrains.kotlin.gradle.multiplatformTests.testProperties.KotlinVersionTestsProperty
import org.jetbrains.kotlin.tooling.core.KotlinToolingVersion
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.ArgumentsProvider
import org.junit.jupiter.params.provider.ArgumentsSource
import org.junit.jupiter.params.support.ParameterDeclarations
import java.util.stream.Stream
import kotlin.streams.asStream

/**
 * JUnit-5 argument source emitting [KmpVersions] triples for `@ParameterizedClass`-annotated KMP
 * test classes. Replaces the JUnit-4 era trio of environment variables
 * (`KGP_VERSION`, `GRADLE_VERSION`, `AGP_VERSION`) with a single class-level annotation.
 *
 * Selection order (first match wins):
 * 1. `-Dkmp.versions.to.run=…` system property — comma-separated list of preset names. Useful for
 *    explicit local debugging.
 * 2. On TeamCity (env `TEAMCITY_VERSION` set), the build sets the trio
 *    `KGP_VERSION` / `GRADLE_VERSION` / `AGP_VERSION` env vars. We return the single
 *    [KmpVersions] of these values. A missing variable fails the run.
 * 3. Otherwise (local runs) — emit [KmpVersionsArgumentsProvider.DEFAULT_PRESETS].
 */
@Retention(AnnotationRetention.RUNTIME)
@ArgumentsSource(KmpVersionsArgumentsProvider::class)
annotation class KmpVersionsSource

class KmpVersionsArgumentsProvider : ArgumentsProvider {
    companion object {
        val DEFAULT_PRESETS: List<KmpVersionPreset> = listOf(BOOTSTRAP, LATEST_STABLE_AGP, STABLE, MIN)
        const val PROPERTY_NAME: String = "kmp.versions.to.run"
    }

    override fun provideArguments(parameters: ParameterDeclarations, context: ExtensionContext): Stream<out Arguments> {
        return resolveVersions().map { Arguments.of(it) }.asStream()
    }

    private fun resolveVersions(): Sequence<KmpVersions> {
        val raw = System.getProperty(PROPERTY_NAME)
        if (!raw.isNullOrBlank()) return parsePresetsFromProperty(raw).asSequence().map { it.resolve() }
        if (System.getenv("TEAMCITY_VERSION") != null) return sequenceOf(resolveVersionsFromEnvironment())
        return DEFAULT_PRESETS.asSequence().map { it.resolve() }
    }

    private fun parsePresetsFromProperty(raw: String): List<KmpVersionPreset> =
        raw.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { name ->
                runCatching { KmpVersionPreset.valueOf(name.uppercase()) }
                    .getOrElse { error("Unknown KMP version preset: '$name'. Allowed: ${KmpVersionPreset.entries.joinToString()}.") }
            }

    /** The versions of this TeamCity build, the same as in `KotlinMppTestProperties.construct`. */
    private fun resolveVersionsFromEnvironment(): KmpVersions {
        val kotlin = KotlinVersionTestsProperty.resolveFromEnvironment()
        val gradle = GradleVersionTestsProperty.resolveFromEnvironment()
        val agp = AndroidGradlePluginVersionTestsProperty.resolveFromEnvironment()
        return KmpVersions(
            kotlin = TestVersion(KotlinToolingVersion(kotlin.version), kotlin.versionAlias),
            gradle = TestVersion(GradleVersion.version(gradle.version), gradle.versionAlias),
            agp = TestVersion(agp.version, agp.versionAlias),
        )
    }
}
