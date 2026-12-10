// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script.notifications

import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.SplitEditorToolbar
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.registerExtension
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.kotlin.idea.core.script.definition.ScriptEditorToolbarProvider
import org.jetbrains.kotlin.idea.core.script.definition.editorToolbar
import org.jetbrains.kotlin.idea.core.script.definitions.ScriptDefinitionProviderImpl
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import javax.swing.JComponent
import javax.swing.JPanel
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
class ScriptEditorToolbarNotificationProviderTest {
    // Each test opens test.custom.kts. In a shared project, the script entity of an earlier test keeps its definition.
    private val projectFixture = kotlinProjectFixture()
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)
    private val project get() = myFixture.project

    @TestDisposable
    lateinit var testRootDisposable: Disposable

    private val notificationProvider = ScriptEditorToolbarNotificationProvider()

    /** The project opens before the test, and no load of the definitions has ended yet. JUnit 3 reused an older project. */
    @BeforeEach
    fun loadDefinitions() {
        val definitionProvider = ScriptDefinitionProviderImpl.getInstance(project)
        definitionProvider.scheduleLoading()
        timeoutRunBlocking(1.minutes) { definitionProvider.awaitLoading() }
    }

    @Test
    fun `test non-script file has no toolbar`(): Unit = onEdt {
        myFixture.configureByText("Test.kt", "fun main() {}")
        assertNull(toolbar())
    }

    @Test
    fun `test kts script has default toolbar with settings at the end`(): Unit = onEdt {
        myFixture.configureByText("test.kts", "val x = 1")
        val toolbar = toolbar() as SplitEditorToolbar
        val settings = ActionManager.getInstance().getAction("KotlinScripts.OpenScriptingSettings")
        assertThat((toolbar.rightToolbar.actionGroup as DefaultActionGroup).childActionsOrStubs.toList()).contains(settings)
    }

    @Test
    fun `test definition creates its own toolbar`(): Unit = onEdt {
        val custom = JPanel()
        registerCustomDefinition { _, _ -> custom }
        myFixture.configureByText("test.custom.kts", "val x = 1")
        assertSame(custom, toolbar())
    }

    @Test
    fun `test toolbar is created once per editor`(): Unit = onEdt {
        var created = 0
        registerCustomDefinition { _, _ -> JPanel().also { created++ } }
        myFixture.configureByText("test.custom.kts", "val x = 1")
        assertSame(toolbar(), toolbar())
        assertEquals(1, created)
    }

    @Test
    fun `test toolbar lifetime ends when provider changes`(): Unit = onEdt {
        var disposed = false
        registerCustomDefinition { _, lifetime -> JPanel().also { Disposer.register(lifetime) { disposed = true } } }
        myFixture.configureByText("test.custom.kts", "val x = 1")
        assertNotNull(toolbar())
        assertFalse(disposed)

        registerCustomDefinition(null)
        assertNull(toolbar())
        assertTrue(disposed)
    }

    @Test
    fun `test definition without provider has no toolbar`(): Unit = onEdt {
        registerCustomDefinition(null)
        myFixture.configureByText("test.custom.kts", "val x = 1")
        assertNull(toolbar())
    }

    @Test
    fun `test provider without component has no toolbar`(): Unit = onEdt {
        registerCustomDefinition { _, _ -> null }
        myFixture.configureByText("test.custom.kts", "val x = 1")
        assertNull(toolbar())
    }

    private fun toolbar(): JComponent? {
        val data = notificationProvider.collectNotificationData(project, myFixture.file.virtualFile) ?: return null
        return data.apply(TextEditorProvider.getInstance().getTextEditor(myFixture.editor))
    }

    private var customProvider: ScriptEditorToolbarProvider? = null
    private var isProviderRegistered = false

    /** A second call replaces the definition of `*.custom.kts` files. */
    private fun registerCustomDefinition(provider: ScriptEditorToolbarProvider?) {
        customProvider = provider
        if (!isProviderRegistered) {
            isProviderRegistered = true
            project.registerExtension(
                ScriptDefinitionsProvider.EP_NAME,
                object : ScriptDefinitionsProvider {
                    override val id: String = "ScriptEditorToolbarProviderTest"
                    override fun provideDefinitions(
                        baseHostConfiguration: ScriptingHostConfiguration,
                        loadedScriptDefinitions: List<ScriptDefinition>,
                    ): Iterable<ScriptDefinition> = listOf(
                        createScriptDefinitionFromTemplate(
                            KotlinType(ScriptWithArgs::class),
                            defaultJvmScriptingHostConfiguration,
                            compilation = {
                                fileExtension("custom.kts")
                                ide.editorToolbar(customProvider)
                            }
                        )
                    )
                },
                testRootDisposable,
            )
        }

        val definitionProvider = ScriptDefinitionProviderImpl.getInstance(project)
        definitionProvider.scheduleLoading()
        runBlocking { definitionProvider.awaitLoading() }
    }

    private fun onEdt(action: () -> Unit) {
        timeoutRunBlocking(1.minutes) { withContext(Dispatchers.EDT) { action() } }
    }
}
