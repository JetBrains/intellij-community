// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.registerExtension
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.core.script.definition.ScriptEditorToolbarProvider
import org.jetbrains.kotlin.idea.core.script.definition.editorToolbar
import org.jetbrains.kotlin.idea.core.script.definitions.ScriptDefinitionProviderImpl
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.script.experimental.api.KotlinType
import kotlin.script.experimental.api.fileExtension
import kotlin.script.experimental.api.ide
import kotlin.script.experimental.host.ScriptDefinition
import kotlin.script.experimental.host.ScriptingHostConfiguration
import kotlin.script.experimental.host.createScriptDefinitionFromTemplate
import kotlin.script.experimental.intellij.ScriptDefinitionsProvider
import kotlin.script.experimental.jvm.defaultJvmScriptingHostConfiguration
import kotlin.script.experimental.templates.ScriptWithArgs
import kotlin.time.Duration.Companion.minutes

@TestApplication
class ReloadScriptConfigurationActionTest {
    // Two tests open test.custom.kts. In a shared project, the script entity of an earlier test keeps its definition.
    private val projectFixture = kotlinProjectFixture()
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)
    private val project get() = myFixture.project

    @TestDisposable
    lateinit var testRootDisposable: Disposable

    private val action = ReloadScriptConfigurationAction()

    /** The project opens before the test, and no load of the definitions has ended yet. JUnit 3 reused an older project. */
    @BeforeEach
    fun loadDefinitions() {
        val definitionProvider = ScriptDefinitionProviderImpl.getInstance(project)
        definitionProvider.scheduleLoading()
        timeoutRunBlocking(1.minutes) { definitionProvider.awaitLoading() }
    }

    @Test
    fun `test reload action is visible by default`(): Unit = onEdt {
        myFixture.configureByText("test.kts", "val x = 1")
        val event = TestActionEvent.createTestEvent(action)
        action.update(event)

        assertTrue(event.presentation.isVisible, "Action should be visible by default")
        assertTrue(event.presentation.isEnabled, "Action should be enabled by default")
    }

    @Test
    fun `test reload action is hidden without editor toolbar`(): Unit = onEdt {
        registerCustomDefinition(editorToolbar = null)

        myFixture.configureByText("test.custom.kts", "val x = 1")
        val event = TestActionEvent.createTestEvent(action)
        action.update(event)

        assertFalse(event.presentation.isVisible, "Action should be hidden without the editor toolbar")
    }

    @Test
    fun `test reload action is visible with custom editor toolbar`(): Unit = onEdt {
        registerCustomDefinition(editorToolbar = { _, _ -> null })

        myFixture.configureByText("test.custom.kts", "val x = 1")
        val event = TestActionEvent.createTestEvent(action)
        action.update(event)

        assertTrue(event.presentation.isVisible, "Action should be visible with the editor toolbar")
        assertTrue(event.presentation.isEnabled, "Action should be enabled with the editor toolbar")
    }

    private fun registerCustomDefinition(editorToolbar: ScriptEditorToolbarProvider?) {
        val customDefinition = createScriptDefinitionFromTemplate(
            KotlinType(ScriptWithArgs::class),
            defaultJvmScriptingHostConfiguration,
            compilation = {
                fileExtension("custom.kts")
                ide.editorToolbar(editorToolbar)
            }
        )

        project.registerExtension(
            ScriptDefinitionsProvider.EP_NAME,
            object : ScriptDefinitionsProvider {
                override val id: String = "ReloadScriptConfigurationActionTest"
                override fun provideDefinitions(
                    baseHostConfiguration: ScriptingHostConfiguration,
                    loadedScriptDefinitions: List<ScriptDefinition>,
                ): Iterable<ScriptDefinition> = listOf(customDefinition)
            },
            testRootDisposable,
        )

        runBlocking { ScriptDefinitionProviderImpl.getInstance(project).awaitLoading() }
    }

    private fun onEdt(action: () -> Unit) {
        timeoutRunBlocking(1.minutes) { withContext(Dispatchers.EDT) { action() } }
    }
}
