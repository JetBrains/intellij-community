// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script.completion

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.registerExtension
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.kotlin.idea.core.script.configurations.KotlinScriptService
import org.jetbrains.kotlin.idea.core.script.definitions.ScriptDefinitionProviderImpl
import org.jetbrains.kotlin.idea.core.script.scriptCodeInsightFixture
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.script.experimental.api.KotlinType
import kotlin.script.experimental.api.ResultWithDiagnostics
import kotlin.script.experimental.api.ScriptAcceptedLocation
import kotlin.script.experimental.api.ScriptCollectedData
import kotlin.script.experimental.api.ScriptCompilationConfiguration
import kotlin.script.experimental.api.ScriptConfigurationRefinementContext
import kotlin.script.experimental.api.acceptedLocations
import kotlin.script.experimental.api.asSuccess
import kotlin.script.experimental.api.collectedAnnotations
import kotlin.script.experimental.api.defaultImports
import kotlin.script.experimental.api.fileExtension
import kotlin.script.experimental.api.ide
import kotlin.script.experimental.api.importScripts
import kotlin.script.experimental.api.refineConfiguration
import kotlin.script.experimental.api.with
import kotlin.script.experimental.host.FileScriptSource
import kotlin.script.experimental.host.ScriptDefinition
import kotlin.script.experimental.host.ScriptingHostConfiguration
import kotlin.script.experimental.host.createScriptDefinitionFromTemplate
import kotlin.script.experimental.intellij.ScriptDefinitionsProvider
import kotlin.script.experimental.jvm.defaultJvmScriptingHostConfiguration
import kotlin.script.experimental.templates.ScriptWithArgs
import kotlin.time.Duration.Companion.minutes

/**
 * A file-level import annotation for a synthetic custom script definition. Used to prove that imported-script
 * completion is definition-agnostic: it relies on the configuration's imported-scripts key, not on `main.kts`.
 */
@Target(AnnotationTarget.FILE)
annotation class CustomImport(val path: String)

/**
 * Verifies that imported-script completion works for an arbitrary script definition with its own import
 * annotation (`@file:CustomImport(...)`), which the definition's refinement handler resolves into the
 * configuration's imported-scripts key. Exercises
 * [org.jetbrains.kotlin.idea.core.script.k2.codeInsight.KotlinImportedScriptCompletionProvider] for a
 * non-`main.kts` definition.
 */
@TestApplication
class KotlinCustomImportScriptDefinitionCompletionTest {
    companion object {
        private val projectFixture = projectFixture(openAfterCreation = true)
    }

    private val myFixture by scriptCodeInsightFixture(projectFixture)
    private val project get() = myFixture.project

    @TestDisposable
    lateinit var testRootDisposable: Disposable

    @Test
    fun `test imported script symbols of a custom definition are completed`() {
        registerCustomImportScriptDefinition()

        myFixture.tempDirFixture.createFile(
            "helper.kts",
            """
            fun helperFromCustom() {}

            fun helperUtility() {}

            private fun helperSecret() {}
            """.trimIndent(),
        )
        val mainFile = myFixture.tempDirFixture.createFile(
            "activate.imports.kts",
            """
            @file:CustomImport("helper.kts")

            helper<caret>
            """.trimIndent(),
        )

        onEdt { myFixture.configureFromExistingVirtualFile(mainFile) }
        runBlocking {
            KotlinScriptService.getInstance(project).load(mainFile)
            IndexingTestUtil.suspendUntilIndexesAreReady(project)
        }

        onEdt {
            myFixture.completeBasic()
            val lookups = myFixture.lookupElementStrings.orEmpty()
            assertThat(lookups).contains("helperFromCustom", "helperUtility")
            assertThat(lookups).doesNotContain("helperSecret")
        }
    }

    private fun registerCustomImportScriptDefinition() {
        val definition = createScriptDefinitionFromTemplate(
            KotlinType(ScriptWithArgs::class),
            defaultJvmScriptingHostConfiguration,
            compilation = {
                fileExtension("imports.kts")
                defaultImports(CustomImport::class)
                ide { acceptedLocations(ScriptAcceptedLocation.Everywhere) }
                refineConfiguration {
                    onAnnotations(CustomImport::class) { context -> resolveImportedScripts(context) }
                }
            },
        )

        project.registerExtension(
            ScriptDefinitionsProvider.EP_NAME,
            object : ScriptDefinitionsProvider {
                override val id: String = "KotlinCustomImportScriptDefinitionCompletionTest"
                override fun provideDefinitions(
                    baseHostConfiguration: ScriptingHostConfiguration,
                    loadedScriptDefinitions: List<ScriptDefinition>,
                ): Iterable<ScriptDefinition> = listOf(definition)
            },
            testRootDisposable,
        )
        runBlocking { ScriptDefinitionProviderImpl.getInstance(project).awaitLoading() }
    }

    private fun resolveImportedScripts(context: ScriptConfigurationRefinementContext): ResultWithDiagnostics<ScriptCompilationConfiguration> {
        val scriptDir = context.script.locationId?.let { File(it).parentFile }
            ?: return context.compilationConfiguration.asSuccess()

        val imported = context.collectedData?.get(ScriptCollectedData.collectedAnnotations).orEmpty()
            .map { it.annotation }
            .filterIsInstance<CustomImport>()
            .map { FileScriptSource(File(scriptDir, it.path)) }

        if (imported.isEmpty()) return context.compilationConfiguration.asSuccess()
        return context.compilationConfiguration.with { importScripts(imported) }.asSuccess()
    }

    private fun onEdt(action: () -> Unit) {
        timeoutRunBlocking(1.minutes) { withContext(Dispatchers.EDT) { action() } }
    }
}
