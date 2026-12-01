// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.gradle.idea.importing.multiplatformTests.k2

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.externalSystem.util.runWriteActionAndGet
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.findOrCreateFile
import com.intellij.openapi.vfs.writeText
import org.gradle.util.GradleVersion
import org.jetbrains.kotlin.idea.codeInsight.gradle.GradleKotlinTestUtils.listRepositories
import org.jetbrains.kotlin.idea.codeInsight.gradle.KotlinGradlePluginVersions
import org.jetbrains.kotlin.idea.search.refIndex.KotlinCompilerReferenceIndexService
import org.jetbrains.kotlin.idea.search.refIndex.bta.BtaKotlinCompilerReferenceIndexApplicabilityProvider
import org.jetbrains.plugins.gradle.importing.GradleImportingTestCase
import org.jetbrains.plugins.gradle.testFramework.util.createBuildFile
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

private val PLUGIN_VERSION = KotlinGradlePluginVersions.V_2_4_0.toString()

/**
 * The explicit CRI generation property makes the Gradle applicability provider applicable regardless of the plugin version.
 * The multiplatform veto is then the only condition that can keep the watcher out.
 */
class KmpCriGateImportingTest : GradleImportingTestCase() {
    @Test
    fun `test a multiplatform import installs no BTA file watcher`() {
        val service = KotlinCompilerReferenceIndexService[myProject]

        createBuildFile {
            withPlugin("org.jetbrains.kotlin.multiplatform", PLUGIN_VERSION)
            withPrefix {
                code(
                    """
                    repositories {
                        ${listRepositories(false, currentGradleVersion.version)}
                    }
                    """.trimIndent()
                )
            }
            withPostfix {
                code("kotlin { jvm() }")
            }
        }
        currentExternalProjectSettings.isResolveModulePerSourceSet = true
        importProject()

        // A second, always-applicable provider must not open the gate
        ApplicationManager.getApplication().extensionArea
            .getExtensionPoint<BtaKotlinCompilerReferenceIndexApplicabilityProvider>(
                "org.jetbrains.kotlin.btaKotlinCompilerReferenceIndexApplicabilityProvider",
            ).registerExtension(
                object : BtaKotlinCompilerReferenceIndexApplicabilityProvider {
                    override fun isApplicable(project: Project): Boolean = true
                },
                testRootDisposable,
            )

        service.installBtaFileWatcherIfApplicable()

        assertFalse(service.isBtaFileWatcherInstalled)
    }

    @Test
    fun `test a JVM-only import installs the BTA file watcher`() {
        val service = KotlinCompilerReferenceIndexService[myProject]

        createBuildFile {
            withPlugin("org.jetbrains.kotlin.jvm", PLUGIN_VERSION)
            withPrefix {
                code(
                    """
                    repositories {
                        ${listRepositories(false, currentGradleVersion.version)}
                    }
                    """.trimIndent()
                )
            }
        }
        currentExternalProjectSettings.isResolveModulePerSourceSet = true
        importProject()

        service.installBtaFileWatcherIfApplicable()

        assertTrue(service.isBtaFileWatcherInstalled)
    }

    override fun setUp() {
        super.setUp()
        assumeTrue(currentGradleVersion >= GradleVersion.version("9.0"))
        runWriteActionAndGet {
            LocalFileSystem.getInstance().findFileByPath(myProject.basePath!!)?.findOrCreateFile("gradle.properties")?.apply {
                writeText("kotlin.compiler.generateCompilerRefIndex=true")
            }
        }
    }
}
