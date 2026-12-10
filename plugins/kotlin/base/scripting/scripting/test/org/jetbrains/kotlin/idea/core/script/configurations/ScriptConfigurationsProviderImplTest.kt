// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script.configurations

import com.intellij.ide.TrustedFilesService
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.replaceService
import com.intellij.util.application
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.idea.core.script.asCompilationConfiguration
import org.jetbrains.kotlin.idea.core.script.modules.KotlinScriptEntityProvider
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.scripting.resolve.KtFileScriptSource
import org.jetbrains.kotlin.scripting.resolve.VirtualFileScriptSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.script.experimental.api.ResultWithDiagnostics
import kotlin.script.experimental.api.ScriptCompilationConfiguration
import kotlin.script.experimental.api.valueOrNull

@TestApplication
class ScriptConfigurationsProviderImplTest {
    companion object {
        private val projectFixture = kotlinProjectFixture()
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)
    private val project get() = myFixture.project

    @TestDisposable
    lateinit var testRootDisposable: Disposable

    @Test
    fun `test untrusted script is not processed`() {
        val file = myFixture.addFileToProject("untrusted.main.kts", "@file:DependsOn(\"evil:payload:1.0\")")
        distrustAllFiles()

        runBlocking { KotlinScriptService.getInstance(project).load(file.virtualFile) }

        assertNull(KotlinScriptEntityProvider.findKotlinScriptEntity(project, file.virtualFile))
    }

    @Test
    fun `test untrusted script of the bundled definition is processed`() {
        val file = myFixture.addFileToProject("untrusted.kts", "val x = 1")
        distrustAllFiles()

        runBlocking { KotlinScriptService.getInstance(project).load(file.virtualFile) }

        assertNotNull(KotlinScriptEntityProvider.findKotlinScriptEntity(project, file.virtualFile))
    }

    private fun distrustAllFiles() {
        application.replaceService(TrustedFilesService::class.java, object : TrustedFilesService {
            override fun isTrusted(file: VirtualFile, project: Project): Boolean = false
            override fun isTrustDecidedByFile(file: VirtualFile, project: Project): Boolean = true
            override fun markExternallyOpened(file: VirtualFile) = Unit
            override fun markExternallyOpenedIfOutsideProject(file: VirtualFile, project: Project) = Unit
        }, testRootDisposable)
    }

    @Test
    fun `test cached configuration is reused for VirtualFileScriptSource`() {
        val file = myFixture.configureByText("test.kts", "val x = 1")
        val virtualFile = file.virtualFile

        runBlocking { KotlinScriptService.getInstance(project).load(virtualFile) }
        val stored = storedConfiguration()

        val result = ScriptConfigurationsProviderImpl.getInstance(project)
            .getScriptCompilationConfiguration(VirtualFileScriptSource(virtualFile), providedConfiguration = null)

        assertTrue(result is ResultWithDiagnostics.Success, "Result must be a success after the configuration is cached")
        assertEquals(stored, result?.valueOrNull()?.configuration, "Cached configuration must be reused as-is")
    }

    @Test
    fun `test cached configuration is reused for KtFileScriptSource`() {
        val file = myFixture.configureByText("test.kts", "val x = 1")
        val virtualFile = file.virtualFile

        runBlocking { KotlinScriptService.getInstance(project).load(virtualFile) }
        val stored = storedConfiguration()

        val result = ScriptConfigurationsProviderImpl.getInstance(project)
            .getScriptCompilationConfiguration(KtFileScriptSource(file as KtFile), providedConfiguration = null)

        assertTrue(result is ResultWithDiagnostics.Success, "Result must be a success after the configuration is cached")
        assertEquals(stored, result?.valueOrNull()?.configuration, "Cached configuration must be reused as-is")
    }

    @Test
    fun `test base configuration is returned without refinement when not yet cached`() {
        // addFileToProject (not configureByText) so the file is never opened: no editor event schedules a
        // background load, the entity stays absent, and we exercise the not-yet-loaded analysis window.
        val file = myFixture.addFileToProject("test.kts", "val x = 1")
        val baseConfiguration = ScriptCompilationConfiguration { }

        val result = ScriptConfigurationsProviderImpl.getInstance(project)
            .getScriptCompilationConfiguration(VirtualFileScriptSource(file.virtualFile), baseConfiguration)

        assertTrue(result is ResultWithDiagnostics.Success, "Result must be a success based on the provided base configuration")
        assertEquals(
            baseConfiguration,
            result?.valueOrNull()?.configuration,
            "Un-refined base configuration must be returned unchanged when nothing is cached yet"
        )
    }

    @Test
    fun `test null is returned when nothing is cached and no base configuration is provided`() {
        val file = myFixture.addFileToProject("test.kts", "val x = 1")

        val result = ScriptConfigurationsProviderImpl.getInstance(project)
            .getScriptCompilationConfiguration(VirtualFileScriptSource(file.virtualFile), providedConfiguration = null)

        assertNull(result, "Without a cached entity and without a base configuration there is nothing to return")
    }

    private fun storedConfiguration(): ScriptCompilationConfiguration {
        val virtualFile = myFixture.file.virtualFile
        val entity = requireNotNull(KotlinScriptEntityProvider.findKotlinScriptEntity(project, virtualFile)) {
            "KotlinScriptEntity must exist after load"
        }
        val snapshot = project.workspaceModel.currentSnapshot
        return requireNotNull(entity.configurationId?.let { snapshot.resolve(it) }?.data?.asCompilationConfiguration()) {
            "Stored compilation configuration must exist after load"
        }
    }
}
