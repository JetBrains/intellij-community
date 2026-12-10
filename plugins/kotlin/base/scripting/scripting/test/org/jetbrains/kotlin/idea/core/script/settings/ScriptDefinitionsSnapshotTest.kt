// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script.settings

import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.CollectionListModel
import com.intellij.ui.components.JBList
import com.intellij.ui.table.TableView
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.kotlin.idea.core.script.definitions.ScriptDefinitionDiscoverySource
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.awt.Component
import kotlin.script.experimental.templates.ScriptWithArgs
import kotlin.time.Duration.Companion.minutes

@TestApplication
class ScriptDefinitionsSnapshotTest {
    companion object {
        private val projectFixture = kotlinProjectFixture()
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)
    private val project get() = myFixture.project

    @BeforeEach
    fun setUp() {
        clearSettings()
    }

    @AfterEach
    fun tearDown() {
        clearSettings()
    }

    @Test
    fun `test a row carries the whole definition and its enabled state`() {
        val item = row("Sample")
        val table = ScriptDefinitionTable(mutableListOf(item))

        assertEquals(2, table.columnCount, "A row is a summary and a checkbox, not a column per field")
        assertEquals(item, table.getValueAt(0, 0))
        assertEquals(true, table.getValueAt(0, 1))
    }

    @Test
    fun `test the second line of a row holds the file pattern and the source`() {
        val detail = row("Sample").detailText

        assertTrue(detail.contains(".sample.kts"), "The second line must name the pattern, was '$detail'")
        assertTrue(detail.contains("Marker file"), "The second line must name the origin, was '$detail'")
    }

    @Test
    fun `test a source line names the origin and its location`() {
        val plugin = ScriptDefinitionDiscoverySource.Provider("com.example.SomeProvider", "Kotlin")
        assertEquals("Plugin", plugin.originText)
        assertEquals("Kotlin", plugin.locationText)

        val marker = ScriptDefinitionDiscoverySource.MarkerFile(jarPath = "/libs/mcp-kts.jar")
        assertEquals("Marker file", marker.originText)
        assertEquals("/libs/mcp-kts.jar", marker.locationText)

        val manual = ScriptDefinitionDiscoverySource.Manual
        assertEquals("Manual Settings", manual.originText)
        assertEquals("", manual.locationText, "A manual row must not name a JAR it cannot attribute")

        assertEquals("", null.originText)
        assertEquals("", null.locationText)
    }

    @Test
    fun `test a definition that cannot be switched off keeps a disabled checkbox`() {
        val table = ScriptDefinitionTable(mutableListOf(row("Fixed", canBeSwitchedOff = false), row("Free")))

        val fixed = table.items.indexOfFirst { it.name == "Fixed" }
        val free = table.items.indexOfFirst { it.name == "Free" }

        assertFalse(table.isCellEditable(fixed, 1), "A definition that cannot be switched off must not be editable")
        assertTrue(table.isCellEditable(free, 1), "A switchable definition must stay editable")
    }

    @Test
    fun `test apply persists order, enabled state, class names and classpath`() {
        val snapshot = ScriptDefinitionsSnapshot(
            definitions = listOf(row("First"), row("Second", enabled = false)),
            definitionClasses = listOf("com.example.A", "com.example.B"),
            classpath = listOf("/libs/my libs/a.jar", """C:\libs\b.jar"""),
        )

        val state = snapshot.toSettingsState()

        assertEquals(listOf("First", "Second"), state.settings.map { it.name })
        assertEquals(listOf("com.example.First", "com.example.Second"), state.settings.map { it.definitionId })
        assertEquals(listOf(true, false), state.settings.map { it.enabled })
        assertEquals(listOf("com.example.A", "com.example.B"), state.parsedClassNames)
        assertEquals(
            listOf("/libs/my libs/a.jar", """C:\libs\b.jar"""),
            state.parsedClasspath,
            "A path holding a space or a drive letter must survive the round trip",
        )
    }

    @Test
    fun `test reset reads the persisted class names and classpath back`() {
        KotlinScriptingSettings.getInstance(project).update {
            it.copy(
                explicitTemplateClassNames = "com.example.A\ncom.example.B",
                explicitTemplateClasspath = "/libs/my libs/a.jar",
            )
        }

        val snapshot = readScriptDefinitionsSnapshot(project)

        assertEquals(listOf("com.example.A", "com.example.B"), snapshot.definitionClasses)
        assertEquals(listOf("/libs/my libs/a.jar"), snapshot.classpath)
    }

    @Test
    fun `test list order survives reset, an edit and apply`() {
        KotlinScriptingSettings.getInstance(project).update {
            it.copy(explicitTemplateClassNames = "com.example.A\ncom.example.B\ncom.example.C")
        }

        val edited = readScriptDefinitionsSnapshot(project).let {
            it.copy(definitionClasses = it.definitionClasses + "com.example.D")
        }
        KotlinScriptingSettings.getInstance(project).update { edited.toSettingsState() }

        assertEquals(
            listOf("com.example.A", "com.example.B", "com.example.C", "com.example.D"),
            readScriptDefinitionsSnapshot(project).definitionClasses,
        )
    }

    /**
     * The settings dialog creates the page on a background thread, so the constructor must touch no Swing component.
     * A headless application skips the AWT thread assertion, so the test reads the fields of the page instead.
     */
    @Test
    fun `test the constructor creates no UI component`() {
        val configurable = KotlinScriptingSettingsConfigurable(project)
        val uiFields = KotlinScriptingSettingsConfigurable::class.java.declaredFields
            .filter { field ->
                field.isAccessible = true
                field.get(configurable) is Component
            }
            .map { it.name }

        assertThat(uiFields).describedAs("Only createComponent() runs on the EDT, so each UI component belongs there").isEmpty()
    }

    @Test
    fun `test apply shows the definitions of the applied class names`() {
        val template = ScriptWithArgs::class.java.name
        timeoutRunBlocking(1.minutes) {
            withContext(Dispatchers.EDT) {
                val configurable = KotlinScriptingSettingsConfigurable(project)
                try {
                    val component = configurable.createComponent()
                    configurable.reset()
                    @Suppress("UNCHECKED_CAST")
                    val definitionClasses = UIUtil.findComponentsOfType(component, JBList::class.java).first().model as CollectionListModel<String>
                    val table = UIUtil.findComponentOfType(component, TableView::class.java)!!
                    fun shownIds() = table.items.map { (it as ScriptDefinitionTableModel).id }

                    definitionClasses.add(template)
                    configurable.apply()
                    assertThat(shownIds()).contains(template)

                    definitionClasses.remove(template)
                    configurable.apply()
                    assertThat(shownIds()).doesNotContain(template)
                }
                finally {
                    configurable.disposeUIResources()
                }
            }
        }
    }

    @Test
    fun `test a detached snapshot compares equal until a row is edited`() {
        val applied = ScriptDefinitionsSnapshot(listOf(row("First")), listOf("com.example.A"), emptyList())
        val detached = applied.copy(definitions = applied.definitions.map { it.copy() })

        assertEquals(applied, detached, "A clean form must not be reported as modified")

        detached.definitions.first().isEnabled = false
        assertFalse(applied == detached, "Clearing the checkbox must be detected as a change")
    }

    @Test
    fun `test the classpath parser splits on a line break only`() {
        assertEquals(
            listOf("/libs/my libs/a.jar", """C:\libs\b.jar"""),
            parseClasspathInput("/libs/my libs/a.jar\n\n  C:\\libs\\b.jar  "),
        )
    }

    @Test
    fun `test the class name parser still splits on every delimiter`() {
        assertEquals(
            listOf("com.example.A", "com.example.B", "com.example.C"),
            parseExplicitTemplateInput("com.example.A com.example.B;com.example.C"),
        )
    }

    @Test
    fun `test a marker file tooltip names its root and its marker`() {
        val source = ScriptDefinitionDiscoverySource.MarkerFile(
            rootName = "mcp-script-definition-0.1.0.jar",
            jarPath = "/Users/me/mcp/build/libs/mcp-script-definition-0.1.0.jar",
            displayLocation = "build/libs/mcp-script-definition-0.1.0.jar",
        )

        val rows = source.tooltipRows("com.example.Script").map { it.label to it.value }

        assertEquals(
            listOf(
                "Definition source:" to "mcp-script-definition-0.1.0.jar",
                "Marker file:" to "META-INF/kotlin/script/templates/com.example.Script.classname",
            ),
            rows,
        )
    }

    @Test
    fun `test a marker file tooltip falls back to the location when no root names it`() {
        val source = ScriptDefinitionDiscoverySource.MarkerFile(displayLocation = "build/classes")

        val rows = source.tooltipRows("com.example.Script").associate { it.label to it.value }

        assertEquals("build/classes", rows["Definition source:"])
    }

    @Test
    fun `test a provider tooltip names the extension class and the plugin id`() {
        val source = ScriptDefinitionDiscoverySource.Provider(
            implementationFqn = "org.jetbrains.kotlin.idea.core.script.definitions.MainKtsScriptDefinitionsProvider",
            pluginName = "Kotlin",
            pluginId = "org.jetbrains.kotlin",
        )

        val rows = source.tooltipRows("org.jetbrains.kotlin.mainKts.MainKtsScript").map { it.label to it.value }

        assertEquals(
            listOf(
                "Definition source:" to "org.jetbrains.kotlin.idea.core.script.definitions.MainKtsScriptDefinitionsProvider",
                "Plugin ID:" to "org.jetbrains.kotlin",
            ),
            rows,
        )
    }

    @Test
    fun `test a manual tooltip names the settings and no JAR`() {
        val rows = ScriptDefinitionDiscoverySource.Manual.tooltipRows("com.example.Manual").map { it.label to it.value }

        assertEquals(
            listOf("Definition source:" to "Manual Settings"),
            rows,
        )
    }

    @Test
    fun `test a path pattern reaches the tooltip, because no row can show it`() {
        val pattern = """^.*\\.settings\\.gradle\\.kts$"""
        val rows = ScriptDefinitionDiscoverySource.Manual.tooltipRows("com.example.Gradle", pattern)
            .associate { it.label to it.value }

        assertEquals(pattern, rows["File pattern:"])
        assertNull(
            ScriptDefinitionDiscoverySource.Manual.tooltipRows("com.example.Gradle").associate { it.label to it.value }["File pattern:"],
            "A definition with no path pattern must not get the row",
        )
    }

    @Test
    fun `test the tooltip renders the definition class above a separator and grayed labels`() {
        val html = listOf(
            TooltipRow("Plugin", "Kotlin"),
            TooltipRow("Plugin ID", "org.jetbrains.kotlin", code = true),
        ).toTooltipHtml("com.example.Script").toString()

        assertTrue(html.contains("<code>com.example.Script</code></div><hr/>"), "The header must render as code above a separator, was '$html'")
        assertTrue(html.contains("<font color=\"") && html.contains(">Plugin</font>"), "A label must be grayed, was '$html'")
        assertTrue(html.contains("<code>org.jetbrains.kotlin</code>"), "A code value must render as code, was '$html'")
        assertEquals(3, html.split("<div style=").size - 1, "Each row must be its own block, was '$html'")
        assertFalse(html.contains("<p>"), "A row must not be a paragraph, was '$html'")
    }

    @Test
    fun `test only a value too long to fit gets a break after each separator`() {
        val short = "com.example.Script"
        val long = "org.jetbrains.kotlin.idea.core.script.definitions.MainKtsScriptDefinitionsProviderLong"

        val html = listOf(TooltipRow("Short", short), TooltipRow("Long", long)).toTooltipHtml("com.example.Header").toString()

        // A break is a real character, so a value that fits must stay the value itself.
        assertTrue(html.contains(short), "A short value must stay literal, was '$html'")
        assertFalse(html.contains("com.\u200bexample"), "A short value must hold no zero-width space, was '$html'")
        assertTrue(html.contains("org.\u200bjetbrains.\u200bkotlin"), "A long value must break after each dot, was '$html'")
    }

    private fun clearSettings() {
        KotlinScriptingSettings.getInstance(project).update { KotlinScriptingSettings.State() }
    }

    private fun row(name: String, enabled: Boolean = true, canBeSwitchedOff: Boolean = true) = ScriptDefinitionTableModel(
        id = "com.example.$name",
        name = name,
        pattern = ".sample.kts",
        filePattern = null,
        source = ScriptDefinitionDiscoverySource.MarkerFile(rootName = "com.example.$name.jar"),
        canBeSwitchedOff = canBeSwitchedOff,
        isEnabled = enabled,
    )
}
