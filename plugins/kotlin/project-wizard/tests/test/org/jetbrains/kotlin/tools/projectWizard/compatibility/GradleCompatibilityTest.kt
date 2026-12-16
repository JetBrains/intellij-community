// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.tools.projectWizard.compatibility

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.compiler.configuration.IdeKotlinVersion
import org.jetbrains.plugins.gradle.jvmcompat.GradleJvmSupportMatrix
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class GradleCompatibilityTest {
    @Test
    fun testDefaultData() {
        val state = KotlinGradleCompatibilityStore.getInstance().state
        assertNotNull(state, "Kotlin Gradle compatibility matrix should exist")
        state ?: return
        assertFalse(state.compatibility.isEmpty(), "Kotlin Gradle compatibility should not be empty")
    }

    @Test
    fun testKotlinVersionGradleCompatibility() {
        val kotlinVersion = KotlinWizardVersionStore.getInstance().state?.kotlinPluginVersion ?: return
        val ideKotlinVersion = IdeKotlinVersion.get(kotlinVersion)

        val compatibility = KotlinGradleCompatibilityStore.allKotlinVersions()
        assertTrue(
            compatibility.contains(ideKotlinVersion),
            "Kotlin/Gradle compatibility matrix should contain current Kotlin version"
        )
        val allGradleVersions = GradleJvmSupportMatrix.getSuggestedGradleVersions()

        assertTrue(
            allGradleVersions.any {
                KotlinGradleCompatibilityStore.kotlinVersionSupportsGradle(ideKotlinVersion, it)
            },
            "Kotlin/Gradle compatibility matrix should support current Kotlin version"
        )
    }
}