// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.gradle.idea.importing.multiplatformTests.k2

import org.jetbrains.kotlin.gradle.multiplatformTests.AbstractKotlinMppGradleImportingTest
import org.jetbrains.kotlin.gradle.multiplatformTests.TestConfigurationDslScope
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.hooks.KotlinMppTestHooks
import org.jetbrains.kotlin.idea.base.projectStructure.ExternalCompilerVersionProvider
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinJpsPluginSettings
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.plugins.gradle.tooling.annotation.PluginTargetVersions
import org.junit.Test

@TestMetadata("multiplatform/core/features/compilerVersionImporting")
class KotlinCompilerVersionImportingTests : AbstractKotlinMppGradleImportingTest() {

    override val allowOnNonMac: Boolean = true

    override fun TestConfigurationDslScope.defaultTestConfiguration() {
        onlyCheckers(KotlinMppTestHooks)
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.1.0+")
    fun testJvmCompilerVersionSet() {
        doTest {
            runAfterImport {
                assertCompilerVersion("2.2.0", "project.main", "project.test")
                assertEquals("Kotlin JPS plugin version in kotlinc.xml", "2.2.0", KotlinJpsPluginSettings.jpsVersion(testProject))
            }
        }
    }

    @Test
    fun testJvmCompilerVersionNotSet() {
        doTest {
            runAfterImport {
                assertCompilerVersion(kotlinPluginVersion.version.toString(), "project.main", "project.test")
            }
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.1.0+")
    fun testMppCompilerVersionSet() {
        doTest {
            runAfterImport {
                assertCompilerVersion("2.2.0", "project.commonMain", "project.commonTest", "project.jvmMain", "project.jvmTest")
            }
        }
    }

    @Test
    fun testMppCompilerVersionNotSet() {
        doTest {
            runAfterImport {
                assertCompilerVersion(
                    kotlinPluginVersion.version.toString(),
                    "project.commonMain", "project.commonTest", "project.jvmMain", "project.jvmTest",
                )
            }
        }
    }

    private fun assertCompilerVersion(expected: String, vararg moduleNames: String) {
        for (moduleName in moduleNames) {
            assertEquals(
                "Kotlin compiler version of module '$moduleName'",
                expected,
                ExternalCompilerVersionProvider.get(getModule(moduleName))?.rawVersion,
            )
        }
    }
}
