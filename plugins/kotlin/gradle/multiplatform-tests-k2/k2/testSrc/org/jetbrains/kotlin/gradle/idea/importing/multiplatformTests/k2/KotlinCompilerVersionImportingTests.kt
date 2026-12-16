// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.gradle.idea.importing.multiplatformTests.k2

import com.intellij.testFramework.TestDataPath
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.K2TestApplication
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpParametrizedClass
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpVersions
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KotlinMppImportingTestSuite
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.kotlinMppImportingFixture
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.hooks.KotlinMppTestHooks
import org.jetbrains.kotlin.idea.base.projectStructure.ExternalCompilerVersionProvider
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinJpsPluginSettings
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.plugins.gradle.tooling.annotation.PluginTargetVersions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestDataPath($$"$PROJECT_ROOT/community/plugins/kotlin/idea/tests/testData/gradle")
@TestMetadata("multiplatform/core/features/compilerVersionImporting")
@K2TestApplication
@KmpParametrizedClass
class KotlinCompilerVersionImportingTests(val versions: KmpVersions) : KotlinMppImportingTestSuite {

    private val mpp by kotlinMppImportingFixture(versions, allowOnNonMac = true) {
        onlyCheckers(KotlinMppTestHooks)
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.1.0+")
    fun testJvmCompilerVersionSet() {
        mpp.doTest {
            runAfterImport {
                assertCompilerVersion("2.2.0", "project.main", "project.test")
                assertEquals("2.2.0", KotlinJpsPluginSettings.jpsVersion(testProject), "Kotlin JPS plugin version in kotlinc.xml")
            }
        }
    }

    @Test
    fun testJvmCompilerVersionNotSet() {
        mpp.doTest {
            runAfterImport {
                assertCompilerVersion(versions.kotlin.version.toString(), "project.main", "project.test")
            }
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.1.0+")
    fun testMppCompilerVersionSet() {
        mpp.doTest {
            runAfterImport {
                assertCompilerVersion("2.2.0", "project.commonMain", "project.commonTest", "project.jvmMain", "project.jvmTest")
            }
        }
    }

    @Test
    fun testMppCompilerVersionNotSet() {
        mpp.doTest {
            runAfterImport {
                assertCompilerVersion(
                    versions.kotlin.version.toString(),
                    "project.commonMain", "project.commonTest", "project.jvmMain", "project.jvmTest",
                )
            }
        }
    }

    private fun assertCompilerVersion(expected: String, vararg moduleNames: String) {
        for (moduleName in moduleNames) {
            assertEquals(
                expected,
                ExternalCompilerVersionProvider.get(mpp.importing.getModule(moduleName))?.rawVersion,
                "Kotlin compiler version of module '$moduleName'",
            )
        }
    }
}
