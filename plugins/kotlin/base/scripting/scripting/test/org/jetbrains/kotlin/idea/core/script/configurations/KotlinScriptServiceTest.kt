// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script.configurations

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileTypes.FileTypes
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileWithoutContent
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.registerExtension
import com.intellij.testFramework.workspaceModel.update
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinCompilerSettings
import org.jetbrains.kotlin.idea.core.script.ScriptDependenciesModificationTracker
import org.jetbrains.kotlin.idea.core.script.definition.moduleSupplier
import org.jetbrains.kotlin.idea.core.script.definitions.ScriptDefinitionProviderImpl
import org.jetbrains.kotlin.idea.core.script.modules.KotlinScriptEntity
import org.jetbrains.kotlin.idea.core.script.modules.KotlinScriptEntityProvider
import org.jetbrains.kotlin.idea.notification.catchNotificationsAsync
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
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

@Target(AnnotationTarget.FILE)
annotation class CircularImport(val path: String)

@TestApplication
class KotlinScriptServiceTest {
    companion object {
        private val projectFixture = kotlinProjectFixture()
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)
    private val project get() = myFixture.project
    private val module get() = myFixture.module

    @TestDisposable
    lateinit var testRootDisposable: Disposable

    @Test
    fun `test script configuration changes notify the traffic light`(): Unit = timeoutRunBlocking {
        val file = myFixture.addFileToProject("status.kts", "val x = 1")
        val states = Channel<Boolean>(Channel.UNLIMITED)
        project.messageBus.connect(testRootDisposable).subscribe(
            DaemonCodeAnalyzer.DAEMON_EVENT_TOPIC,
            object : DaemonCodeAnalyzer.DaemonListener {
                override fun daemonStatusChanged() {
                    states.trySend(ReadAction.computeBlocking<Boolean, RuntimeException> {
                        KotlinScriptEntityProvider.findKotlinScriptEntity(project, file.virtualFile) != null
                    })
                }
            }
        )

        KotlinScriptService.getInstance(project).load(file.virtualFile)
        assertTrue(states.receive(), "The configuration must exist when the traffic light is notified")

        val entity = requireNotNull(KotlinScriptEntityProvider.findKotlinScriptEntity(project, file.virtualFile))
        project.workspaceModel.update { storage -> storage.removeEntity(entity) }
        assertFalse(states.receive(), "The notification must include a return to the suspended status")
    }

    @Test
    fun `test load creates workspace model entity for kts file`() {
        val file = myFixture.configureByText("test.kts", "val x = 1")

        runBlocking {
            KotlinScriptService.getInstance(project).load(file.virtualFile)
        }

        assertNotNull(
            KotlinScriptEntityProvider.findKotlinScriptEntity(project, file.virtualFile),
            "KotlinScriptEntity must be created after load"
        )
    }

    @Test
    fun `test load is idempotent`() {
        val file = myFixture.configureByText("test.kts", "val x = 1")

        runBlocking {
            KotlinScriptService.getInstance(project).load(file.virtualFile)
            KotlinScriptService.getInstance(project).load(file.virtualFile)
        }

        val entities = project.workspaceModel.currentSnapshot
            .entities(KotlinScriptEntity::class.java)
            .filter { it.virtualFileUrl.url.endsWith("test.kts") }
            .toList()
        assertEquals(1, entities.size, "Exactly one entity must exist after loading the same file twice")
    }

    @Test
    fun `test load stores containing module when compiler allows scripts in source roots`() {
        val settings = KotlinCompilerSettings.getInstance(project)
        val arguments = settings.settings.additionalArguments
        settings.update { additionalArguments = "-Xallow-any-scripts-in-source-roots" }
        try {
            val file = myFixture.configureByText("test.kts", "val x = 1")

            runBlocking {
                KotlinScriptService.getInstance(project).load(file.virtualFile)
            }

            val entity = requireNotNull(KotlinScriptEntityProvider.findKotlinScriptEntity(project, file.virtualFile))
            assertEquals(listOf(ModuleId(module.name)), entity.relatedModuleIds)
        } finally {
            settings.update { additionalArguments = arguments }
        }
    }

    @Test
    fun `test load stores module from definition moduleSupplier`() {
        registerModuleSupplierScriptDefinition()
        val file = myFixture.configureByText("test.module.kts", "val x = 1")

        runBlocking {
            KotlinScriptService.getInstance(project).load(file.virtualFile)
        }

        val entity = requireNotNull(KotlinScriptEntityProvider.findKotlinScriptEntity(project, file.virtualFile))
        assertEquals(listOf(ModuleId(module.name)), entity.relatedModuleIds)
    }

    @Test
    fun `test load does not create entities for circular imported scripts`() = runBlocking {
        registerCircularImportScriptDefinition()

        val first = myFixture.tempDirFixture.createFile(
            "first.imports.kts",
            """
            @file:CircularImport("second.imports.kts")

            val first = 1
            """.trimIndent(),
        )
        val second = myFixture.tempDirFixture.createFile(
            "second.imports.kts",
            """
            @file:CircularImport("first.imports.kts")

            val second = 2
            """.trimIndent(),
        )

        KotlinScriptService.getInstance(project).load(first)

        assertNull(
            KotlinScriptEntityProvider.findKotlinScriptEntity(project, first),
            "Circular imported scripts must not create an entity for the entry script"
        )
        assertNull(
            KotlinScriptEntityProvider.findKotlinScriptEntity(project, second),
            "Circular imported scripts must not create an entity for transitively imported scripts"
        )
    }

    @Test
    fun `test load names the file type of a kts file that is not Kotlin`() = runBlocking {
        val file = LightVirtualFile("plain.kts", FileTypes.PLAIN_TEXT, "val x = 1")

        val notifications = catchNotificationsAsync(project, "KotlinScriptNotificationGroup", testRootDisposable) {
            KotlinScriptService.getInstance(project).load(file)
        }

        assertTrue(notifications.single().content.endsWith("its file type is 'Text'"), notifications.joinToString { it.content })
    }

    @Test
    fun `test load skips a file without content`() = runBlocking {
        val file = object : LightVirtualFile("build.gradle.kts", FileTypes.PLAIN_TEXT, ""), VirtualFileWithoutContent {}

        val notifications = catchNotificationsAsync(project, "KotlinScriptNotificationGroup", testRootDisposable) {
            KotlinScriptService.getInstance(project).load(file)
        }

        assertThat(notifications).isEmpty()
    }

    @Test
    fun `test load skips file rejected by processing filter`() {
        project.registerExtension(
            KotlinScriptProcessingFilter.EP_NAME,
            object : KotlinScriptProcessingFilter {
                override fun shouldProcessScript(virtualFile: VirtualFile): Boolean = false
            },
            testRootDisposable
        )

        val file = myFixture.configureByText("test2.kts", "val x = 1")

        runBlocking {
            KotlinScriptService.getInstance(project).load(file.virtualFile)
        }

        assertNull(
            KotlinScriptEntityProvider.findKotlinScriptEntity(project, file.virtualFile),
            "KotlinScriptEntity must NOT be created when filter rejects the file"
        )
    }

    @Test
    fun `test reload removes existing entity and creates a new one`() {
        val file = myFixture.configureByText("test.kts", "val x = 1")

        runBlocking {
            KotlinScriptService.getInstance(project).load(file.virtualFile)
        }
        assertNotNull(KotlinScriptEntityProvider.findKotlinScriptEntity(project, file.virtualFile))

        runBlocking {
            KotlinScriptService.getInstance(project).reload(file.virtualFile)
        }

        assertNotNull(
            KotlinScriptEntityProvider.findKotlinScriptEntity(project, file.virtualFile),
            "KotlinScriptEntity must exist after reload"
        )
    }

    @Test
    fun `test load reloads a script with an outdated definition`() = runBlocking {
        val script = myFixture.addFileToProject("outdated.claimed.kts", "val x = 1").virtualFile
        val service = KotlinScriptService.getInstance(project)
        service.load(script)
        project.registerExtension(
            ScriptDefinitionsProvider.EP_NAME,
            object : ScriptDefinitionsProvider {
                override val id: String = "KotlinScriptServiceTestClaiming"
                override fun provideDefinitions(
                    baseHostConfiguration: ScriptingHostConfiguration,
                    loadedScriptDefinitions: List<ScriptDefinition>,
                ): Iterable<ScriptDefinition> = listOf(definitionFor("claimed.kts"))
            },
            testRootDisposable,
        )
        ScriptDefinitionProviderImpl.getInstance(project).awaitLoading()
        assertTrue(service.hasOutdatedDefinition(script), "A new definition must make the script outdated")

        service.load(script)

        assertFalse(service.hasOutdatedDefinition(script), "A load must reload the outdated script")
    }

    @Test
    fun `test workspace model listener drops script caches before script entity change`() = runBlocking {
        val file = myFixture.addFileToProject("test.kts", "val x = 1")
        KotlinScriptService.getInstance(project).load(file.virtualFile)

        val tracker = ScriptDependenciesModificationTracker.getInstance(project)
        val countBefore = tracker.modificationCount

        val entity = requireNotNull(KotlinScriptEntityProvider.findKotlinScriptEntity(project, file.virtualFile))
        project.workspaceModel.update { storage ->
            storage.removeEntity(entity)
        }

        assertTrue(
            tracker.modificationCount > countBefore,
            "Workspace model listener must drop Kotlin script caches before entity changes are applied"
        )
    }

    @Test
    fun `test scheduleReloadOutdatedOpenScripts waits for the scheduled load of the definitions`() = runBlocking {
        var provided = definitionFor("first.kts")
        project.registerExtension(
            ScriptDefinitionsProvider.EP_NAME,
            object : ScriptDefinitionsProvider {
                override val id: String = "KotlinScriptServiceTestMutable"
                override fun provideDefinitions(
                    baseHostConfiguration: ScriptingHostConfiguration,
                    loadedScriptDefinitions: List<ScriptDefinition>,
                ): Iterable<ScriptDefinition> = listOf(provided)
            },
            testRootDisposable,
        )
        val definitionProvider = ScriptDefinitionProviderImpl.getInstance(project)
        definitionProvider.awaitLoading()
        assertTrue(providedExtensions().contains("first.kts"), "first.kts must be provided before the reload")

        provided = definitionFor("second.kts")
        definitionProvider.scheduleLoading()
        KotlinScriptService.getInstance(project).scheduleReloadOutdatedOpenScripts().join()

        val after = providedExtensions()
        assertFalse(after.contains("first.kts"), "first.kts must be gone after the reload")
        assertTrue(after.contains("second.kts"), "second.kts must be provided after the reload")
    }

    @Test
    fun `test scheduleReloadOutdatedOpenScripts waits for the scheduled load when no script is open`() = runBlocking {
        val openScripts = readAction {
            FileEditorManager.getInstance(project).openFiles.filter { it.name.endsWith(".kts") }
        }
        assertThat(openScripts).describedAs("This test needs a fixture with no open script").isEmpty()

        val provider = ScriptDefinitionProviderImpl.getInstance(project)
        val before = provider.cachedProvidedDefinitions

        provider.scheduleLoading()
        KotlinScriptService.getInstance(project).scheduleReloadOutdatedOpenScripts().join()

        assertNotSame(before, provider.cachedProvidedDefinitions, "The definition cache must be rebuilt even with no open script")
    }

    private fun providedExtensions(): List<String> =
        ScriptDefinitionProviderImpl.getInstance(project).cachedProvidedDefinitions.map { it.fileExtension }

    private fun definitionFor(extension: String): ScriptDefinition = createScriptDefinitionFromTemplate(
        KotlinType(ScriptWithArgs::class),
        defaultJvmScriptingHostConfiguration,
        compilation = {
            fileExtension(extension)
            ide { acceptedLocations(ScriptAcceptedLocation.Everywhere) }
        },
    )

    private fun registerCircularImportScriptDefinition() {
        registerScriptDefinition(
            createScriptDefinitionFromTemplate(
                KotlinType(ScriptWithArgs::class),
                defaultJvmScriptingHostConfiguration,
                compilation = {
                    fileExtension("imports.kts")
                    defaultImports(CircularImport::class)
                    ide { acceptedLocations(ScriptAcceptedLocation.Everywhere) }
                    refineConfiguration {
                        onAnnotations(CircularImport::class) { context -> resolveImportedScripts(context) }
                    }
                },
            )
        )
    }

    private fun registerModuleSupplierScriptDefinition() {
        registerScriptDefinition(
            createScriptDefinitionFromTemplate(
                KotlinType(ScriptWithArgs::class),
                defaultJvmScriptingHostConfiguration,
                compilation = {
                    fileExtension("module.kts")
                    ide { acceptedLocations(ScriptAcceptedLocation.Everywhere) }
                    ide.moduleSupplier { _, _ -> ModuleId(module.name) }
                },
            )
        )
    }

    private fun registerScriptDefinition(definition: ScriptDefinition) {
        project.registerExtension(
            ScriptDefinitionsProvider.EP_NAME,
            object : ScriptDefinitionsProvider {
                override val id: String = "KotlinScriptServiceTest"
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
            .filterIsInstance<CircularImport>()
            .map { FileScriptSource(File(scriptDir, it.path)) }

        if (imported.isEmpty()) return context.compilationConfiguration.asSuccess()
        return context.compilationConfiguration.with { importScripts(imported) }.asSuccess()
    }

}
