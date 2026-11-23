// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.maven.configuration

import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.idea.compiler.configuration.IdeKotlinVersion

@ApiStatus.Internal
class KotlinMaxJvmTargetData(
    newestKotlinVersion: String,
    private val ranges: List<KotlinMaxJvmTargetRange>
) {
    private val newestVersion = IdeKotlinVersion.get(newestKotlinVersion)

    /**
     * Uses the last known JVM target limit for unknown newer Kotlin versions.
     */
    fun getMaxJvmTarget(version: IdeKotlinVersion): Int? {
        findMaxJvmTarget(version)?.let { return it }
        return if (version > newestVersion) findMaxJvmTarget(newestVersion) else null
    }

    private fun findMaxJvmTarget(version: IdeKotlinVersion): Int? =
        ranges.firstOrNull { version in it }?.maxJvmTarget
}

/**
 * Includes [fromVersion] and excludes [toVersion], ignoring prerelease suffixes.
 * Null bounds are unbounded.
 */
@ApiStatus.Internal
class KotlinMaxJvmTargetRange(
    fromVersion: String?,
    toVersion: String?,
    val maxJvmTarget: Int,
) {
    private val lowerBound: KotlinVersion? = parseBound(fromVersion)
    private val upperBound: KotlinVersion? = parseBound(toVersion)

    private fun parseBound(version: String?): KotlinVersion? =
        version?.let { IdeKotlinVersion.get(it).kotlinVersion }

    operator fun contains(version: IdeKotlinVersion): Boolean {
        val kotlinVersion = version.kotlinVersion
        return (lowerBound == null || lowerBound <= kotlinVersion) &&
                (upperBound == null || kotlinVersion < upperBound)
    }
}
