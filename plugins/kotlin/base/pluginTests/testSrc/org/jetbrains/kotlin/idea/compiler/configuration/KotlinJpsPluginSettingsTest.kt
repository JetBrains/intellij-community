// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.compiler.configuration

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.jetbrains.kotlin.idea.compiler.configuration.IdeKotlinVersion.Companion.get
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinJpsPluginSettings.Companion.shouldImportKotlinJpsPluginVersionFromExternalBuildSystem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.fail
import org.junit.jupiter.api.Test

@TestApplication
class KotlinJpsPluginSettingsTest {
    companion object {
        private val projectFixture = projectFixture()
    }

    private val project: Project get() = projectFixture.get()

    @TestDisposable
    lateinit var testRootDisposable: Disposable

    @Test
    fun `test shouldImportKotlinJpsPluginVersionFromExternalBuildSystem`() {
        try {
            shouldImportKotlinJpsPluginVersionFromExternalBuildSystem(get("1.6.0"))
            fail(
                "shouldImportKotlinJpsPluginVersionFromExternalBuildSystem should fail when the version is lower than " +
                        "${KotlinJpsPluginSettings.jpsMinimumSupportedVersion}"
            )
        } catch (ignored: IllegalArgumentException) {
        }
        assertEquals(false, shouldImportKotlinJpsPluginVersionFromExternalBuildSystem(get("1.7.0-Beta-1234")))
        assertEquals(true, shouldImportKotlinJpsPluginVersionFromExternalBuildSystem(get("1.7.0")))
        assertEquals(true, shouldImportKotlinJpsPluginVersionFromExternalBuildSystem(get("1.7.10-Beta-1234")))
        assertEquals(true, shouldImportKotlinJpsPluginVersionFromExternalBuildSystem(get("1.7.10")))
    }

    @Test
    fun `test multiple project import with different build systems`() {
        withRegistryKey("kotlin.jps.cache.external.system.id") {
            // Initial JPS setup
            importKotlinJpsVersionAndCheck("1.8.0", "", "1.8.0")

            // Switch to the external build system
            importKotlinJpsVersionAndCheck("1.7.21", "Maven", "1.7.21")

            // Upgrade and downgrade in one build system
            importKotlinJpsVersionAndCheck("1.8.0", "Maven", "1.8.0")
            importKotlinJpsVersionAndCheck("1.7.21", "Maven", "1.7.21")

            // Switch to another build system with the version upgrade
            importKotlinJpsVersionAndCheck("1.8.0", "Gradle", "1.8.0")

            // Same version, but another build system
            importKotlinJpsVersionAndCheck("1.8.0", "Bazel", "1.8.0", "Gradle")

            // Switch to another build system with the version downgrade
            importKotlinJpsVersionAndCheck("1.7.21", "Maven", "1.8.0", "Gradle")
        }
    }

    @Test
    fun `test checkJpsVersion rejects Kotlin 2_6_0 and later without the Build Tools API`() {
        setBuildToolsApiEnabled(false)
        assertNull(KotlinJpsPluginSettings.checkJpsVersion("2.5.20", project))
        for (version in listOf("2.6.0-dev-1234", "2.6.0-Beta1", "2.6.0", "2.7.0")) {
            val error = KotlinJpsPluginSettings.checkJpsVersion(version, project)
            assertTrue(error is NewCompilerVersion, "$version: $error")
            assertEquals(KotlinJpsPluginSettingsTestUtil.legacyCompilerRejectionMessage(version), error?.message)
        }
    }

    @Test
    fun `test checkJpsVersion accepts Kotlin 2_6_0 and later with the Build Tools API`() {
        setBuildToolsApiEnabled(true)
        for (version in listOf("2.5.20", "2.6.0-Beta1", "2.6.0", "2.7.0")) {
            assertNull(KotlinJpsPluginSettings.checkJpsVersion(version, project), version)
        }
    }

    @Test
    fun `test supportedJpsVersion rejects Kotlin 2_6_0 without the Build Tools API`() {
        setBuildToolsApiEnabled(false)
        setProjectJpsVersion("2.6.0")

        assertEquals(
            JpsVersionSupport.Unsupported(KotlinJpsPluginSettingsTestUtil.legacyCompilerRejectionMessage("2.6.0")),
            KotlinJpsPluginSettings.supportedJpsVersion(project),
        )
    }

    @Test
    fun `test supportedJpsVersion accepts Kotlin 2_6_0 with the Build Tools API`() {
        setBuildToolsApiEnabled(true)
        setProjectJpsVersion("2.6.0")

        assertEquals(JpsVersionSupport.Supported("2.6.0"), KotlinJpsPluginSettings.supportedJpsVersion(project))
    }

    @Test
    fun `test supportedJpsVersion falls back for a compiler older than the minimum`() {
        setBuildToolsApiEnabled(false)
        setProjectJpsVersion("1.5.0")

        assertEquals(
            JpsVersionSupport.Supported(KotlinJpsPluginSettings.fallbackVersionForOutdatedCompiler),
            KotlinJpsPluginSettings.supportedJpsVersion(project),
        )
    }

    @Test
    fun `test the bundled Kotlin JPS builder needs the registry key and Kotlin 2_5_20 or later`() {
        setBuildToolsApiEnabled(false)
        assertFalse(KotlinArtifactsDownloader.isBuildToolsApiEnabled("2.6.0"))

        setBuildToolsApiEnabled(true)
        assertFalse(KotlinArtifactsDownloader.isBuildToolsApiEnabled("2.5.10"))
        assertTrue(KotlinArtifactsDownloader.isBuildToolsApiEnabled("2.5.20"))
        assertTrue(KotlinArtifactsDownloader.isBuildToolsApiEnabled("2.6.0-Beta1"))
        assertTrue(KotlinArtifactsDownloader.isBuildToolsApiEnabled("2.6.0"))
    }

    private fun setBuildToolsApiEnabled(enabled: Boolean) =
        KotlinJpsPluginSettingsTestUtil.setBuildToolsApiEnabled(enabled, testRootDisposable)

    private fun setProjectJpsVersion(version: String) =
        KotlinJpsPluginSettingsTestUtil.setProjectJpsVersion(project, version, testRootDisposable)

    private fun importKotlinJpsVersionAndCheck(
        versionToSetup: String,
        buildSystem: String,
        expectedVersion: String,
        expectedBuildSystem: String = buildSystem,
        isDelegated: Boolean = false,
    ) {
        val kotlinJpsPluginSettings = KotlinJpsPluginSettings.getInstance(project)
        val currentVersion = kotlinJpsPluginSettings.settings.version
        val currentBuildSystem = kotlinJpsPluginSettings.settings.externalSystemId

        KotlinJpsPluginSettings.importKotlinJpsVersionFromExternalBuildSystem(project, versionToSetup, isDelegated, buildSystem)

        val actualVersion = kotlinJpsPluginSettings.settings.version
        val actualBuildSystem = kotlinJpsPluginSettings.settings.externalSystemId

        assertEquals(
            expectedVersion,
            actualVersion,
            "Try to setup $versionToSetup from $buildSystem to $currentVersion from ${currentBuildSystem.ifEmpty { "<no build system provided>" }}.\n" +
                    "Expected: $expectedVersion from $buildSystem, but got: $actualVersion from ${actualBuildSystem.ifEmpty { "<no build system provided>" }}",
        )
        assertEquals(
            expectedBuildSystem,
            actualBuildSystem,
            "Try to setup Kotlin JPS version from ${buildSystem.ifEmpty { "<no build system provided>" }}. But $actualBuildSystem was set",
        )
    }

    private fun withRegistryKey(key: String, block: () -> Unit) {
        Registry.get(key).setValue(true)
        block()
    }
}
