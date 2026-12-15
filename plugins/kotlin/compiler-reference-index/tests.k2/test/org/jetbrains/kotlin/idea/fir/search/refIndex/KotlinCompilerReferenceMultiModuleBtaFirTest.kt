// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.search.refIndex

import com.intellij.jarRepository.RemoteRepositoriesConfiguration
import com.intellij.jarRepository.RemoteRepositoryDescription
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.testFramework.SkipSlowTestLocally
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.artifacts.KotlinJpsBuilderTestArtifacts
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinArtifactsDownloader
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinCompilerWorkspaceSettings
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinJpsPluginSettings
import org.jetbrains.kotlin.idea.search.refIndex.AbstractKotlinCompilerReferenceMultiModuleTest
import org.jetbrains.kotlin.idea.search.refIndex.KotlinCompilerReferenceIndexStorageProvider
import org.jetbrains.kotlin.idea.search.refIndex.jps.isJpsBtaCriProvider
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.io.path.isDirectory
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the multi-module compiler reference index tests on JPS builds that compile through the Build Tools API.
 *
 * The registry key turns the runner on. The build uses the in-repo JPS builder, and the JPS BTA provider reads
 * the index from each module target's data root.
 */
@SkipSlowTestLocally
@TestApplication
@RegistryKey(key = "kotlin.jps.use.build.tools.api", value = "true")
class KotlinCompilerReferenceMultiModuleBtaFirTest : AbstractKotlinCompilerReferenceMultiModuleTest() {

    @BeforeEach
    fun setUp(): Unit = timeoutRunBlocking(timeout = 10.minutes, coroutineName = "Prepare Kotlin $PINNED_KOTLIN_VERSION") {
        // The daemon execution policy compiles through the daemon, which writes no compiler reference index
        KotlinCompilerWorkspaceSettings.getInstance(project).enableDaemon = false
        withContext(Dispatchers.EDT) {
            runWriteAction { KotlinJpsPluginSettings.getInstance(project).setVersion(PINNED_KOTLIN_VERSION) }
        }
        setUpExperimentalKotlinRepository()
        withContext(Dispatchers.IO) {
            coroutineToIndicator { indicator ->
                ensureJpsPluginDependencies(indicator)
            }
        }
    }

    override fun rebuildProject() {
        super.rebuildProject()
        // The old JPS provider passes the inherited assertions too, so pin the provider that served the build
        assertTrue(
            KotlinCompilerReferenceIndexStorageProvider.getApplicableProvider(project).isJpsBtaCriProvider(),
            "Expected the JPS BTA provider after a BTA build",
        )
    }

    @Test
    fun `test a usage comes from the JPS cri data`() {
        val utilFile = myFixture.addFileToProject("util.kt", "package one\nopen class Util")
        myFixture.addFileToProject("usage.kt", "package two\nimport one.Util\nfun usage() = Util()")
        myFixture.addFileToProject("unrelated.kt", "package two\nfun unrelated() = 1")

        installCompiler()
        rebuildProject()

        val utilClass = runReadActionBlocking { (utilFile as KtFile).declarations.filterIsInstance<KtClass>().single() }
        val usageFileNames = getReferentFiles(utilClass, false) ?: error("no usages found for one.Util")
        assertTrue("usage.kt" in usageFileNames, "Expected usage.kt among $usageFileNames")
        assertFalse("unrelated.kt" in usageFileNames, "Expected no unrelated.kt among $usageFileNames")
    }

    private fun setUpExperimentalKotlinRepository() {
        // Kotlin dev builds are not on Maven Central, and the lazy download reads the project's repository list
        val configuration = RemoteRepositoriesConfiguration.getInstance(project)
        if (configuration.repositories.none { it.url == KOTLIN_EXPERIMENTAL_REPOSITORY_URL }) {
            configuration.setRepositories(
                configuration.repositories + RemoteRepositoryDescription(
                    "kotlin-experimental",
                    "Kotlin experimental repository",
                    KOTLIN_EXPERIMENTAL_REPOSITORY_URL
                )
            )
        }
    }

    private fun ensureJpsPluginDependencies(indicator: ProgressIndicator) {
        val prepared = KotlinArtifactsDownloader.lazyDownloadMissingJpsPluginDependencies(
            project = project,
            jpsVersion = PINNED_KOTLIN_VERSION,
            indicator = indicator,
            onError = { fail("Cannot prepare Kotlin $PINNED_KOTLIN_VERSION for the test: $it") }
        )
        assertTrue(prepared, "Cannot prepare Kotlin $PINNED_KOTLIN_VERSION for the test")
        // The version gate treats the implementation as optional, but the BTA runner requires it
        assertTrue(
            KotlinArtifactsDownloader.getBuildToolsImplDirectory(PINNED_KOTLIN_VERSION).isDirectory(),
            "The Build Tools API implementation for Kotlin $PINNED_KOTLIN_VERSION is missing",
        )
    }

    companion object {
        // TODO Pin a released Kotlin 2.5.20 once it's released, because the dev build resolves only from the experimental repository
        // The bundled Kotlin 2.4.21 predates the Build Tools API implementation, so the tests cannot run on it. The
        // version follows the implementation of the builder tests, so both compile with the same one.
        private val PINNED_KOTLIN_VERSION = KotlinJpsBuilderTestArtifacts.BUILD_TOOLS_IMPL_BOOTSTRAP_VERSION
        private const val KOTLIN_EXPERIMENTAL_REPOSITORY_URL = "https://packages.jetbrains.team/maven/p/kt/experimental"
    }
}
