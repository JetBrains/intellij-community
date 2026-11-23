// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.maven.configuration

import org.jetbrains.kotlin.idea.compiler.configuration.IdeKotlinVersion
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class KotlinMaxJvmTargetDataTest {
    private val data = KotlinMaxJvmTargetData(
        newestKotlinVersion = "2.4.21",
        ranges = listOf(
            KotlinMaxJvmTargetRange(fromVersion = "2.4.0", toVersion = "2.4.30", maxJvmTarget = 26),
            KotlinMaxJvmTargetRange(fromVersion = "2.3.0", toVersion = "2.3.30", maxJvmTarget = 25)
        )
    )

    @Test
    fun `max JVM target`() {
        assertEquals(25, getMaxJvmTarget("2.3.10"))
        assertEquals(26, getMaxJvmTarget("2.4.21"))
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(
        "2.3.0-Beta1, 25",
        "2.3.0-RC, 25",
        "2.3.0-dev-123, 25",
        "2.4.0-Beta1, 26",
        "2.4.0-RC, 26",
        "2.4.0-dev-123, 26"
    )
    fun `prerelease versions`(version: String, expectedTarget: Int) {
        assertEquals(expectedTarget, getMaxJvmTarget(version))
    }

    @Test
    fun `range bounds`() {
        assertEquals(26, getMaxJvmTarget("2.4.0"))
        assertNull(getMaxJvmTarget("2.3.30"))
        assertNull(getMaxJvmTarget("2.3.30-RC"))
    }

    @Test
    fun `newer Kotlin versions`() {
        assertEquals(26, getMaxJvmTarget("2.5.0"))
        assertEquals(26, getMaxJvmTarget("2.5.0-Beta1"))
    }

    @Test
    fun `unknown older versions`() {
        assertNull(getMaxJvmTarget("2.2.21"))
        assertNull(getMaxJvmTarget("2.2.0-Beta1"))
    }

    @Test
    fun `open ranges`() {
        val dataWithOpenRanges = KotlinMaxJvmTargetData(
            newestKotlinVersion = "9.9.0",
            ranges = listOf(
                KotlinMaxJvmTargetRange(fromVersion = "2.4.0", toVersion = null, maxJvmTarget = 26),
                KotlinMaxJvmTargetRange(fromVersion = null, toVersion = "2.0.0", maxJvmTarget = 16)
            )
        )

        assertEquals(26, dataWithOpenRanges.getMaxJvmTarget(IdeKotlinVersion.get("3.0.0")))
        assertEquals(16, dataWithOpenRanges.getMaxJvmTarget(IdeKotlinVersion.get("1.0.0")))
    }

    private fun getMaxJvmTarget(version: String): Int? = data.getMaxJvmTarget(IdeKotlinVersion.get(version))
}
