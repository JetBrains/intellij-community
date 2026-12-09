// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.formatter

import com.intellij.application.options.CodeStyle
import com.intellij.openapi.application.EDT
import com.intellij.openapi.util.JDOMUtil
import com.intellij.psi.codeStyle.CodeStyleScheme
import com.intellij.psi.codeStyle.CodeStyleSettings
import com.intellij.psi.codeStyle.CodeStyleSettingsManager
import com.intellij.psi.impl.source.codeStyle.json.CodeStyleSchemeJsonExporter
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jdom.Element
import org.jetbrains.kotlin.idea.core.formatter.KotlinPackageEntry
import org.jetbrains.kotlin.idea.formatter.KotlinObsoleteCodeStyle
import org.jetbrains.kotlin.idea.formatter.KotlinObsoleteStyleGuide
import org.jetbrains.kotlin.idea.formatter.KotlinPredefinedCodeStyle
import org.jetbrains.kotlin.idea.formatter.KotlinStyleGuideCodeStyle
import org.jetbrains.kotlin.idea.formatter.ProjectCodeStyleImporter
import org.jetbrains.kotlin.idea.formatter.kotlinCommonSettings
import org.jetbrains.kotlin.idea.formatter.kotlinCustomSettings
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.time.Duration.Companion.minutes


@TestApplication
class KotlinCodeStyleSettingsTest {
    private val project get() = projectFixture.get()

    @Test
    fun `test json export with official code style`(): Unit = doTestWithJson(KotlinStyleGuideCodeStyle.INSTANCE, "officialCodeStyle")
    @Test
    fun `test json export with obsolete code style`(): Unit = doTestWithJson(KotlinObsoleteCodeStyle.INSTANCE, "obsoleteCodeStyle")

    // Default code style should be different to the obsolete one
    @Test
    fun `test compare code styles`(): Unit = compareCodeStyle { KotlinObsoleteStyleGuide.apply(it) }
    @Test
    fun `test compare different import`(): Unit = compareCodeStyle {
        it.kotlinCustomSettings.PACKAGES_TO_USE_STAR_IMPORTS.addEntry(KotlinPackageEntry("not.my.package.name", true))
        it.kotlinCommonSettings.BRACE_STYLE = 10
    }

    @Test
    fun `test compare different layout`(): Unit = compareCodeStyle {
        it.kotlinCustomSettings.PACKAGES_IMPORT_LAYOUT.addEntry(KotlinPackageEntry("my.package.name", true))
        it.kotlinCommonSettings.BRACE_STYLE = 10
    }

    @Test
    fun `test write official code style scheme`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTestWithScheme(KotlinStyleGuideCodeStyle.INSTANCE, "officialCodeStyleScheme.xml")
    }
    @Test
    fun `test write obsolete code style scheme`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTestWithScheme(KotlinObsoleteCodeStyle.INSTANCE, "obsoleteCodeStyleScheme.xml")
    }

    @Test
    fun `test read official code style scheme`(): Unit = testRead(KotlinStyleGuideCodeStyle.INSTANCE, "officialCodeStyleScheme.xml")
    @Test
    fun `test read obsolete code style scheme`(): Unit = testRead(KotlinObsoleteCodeStyle.INSTANCE, "obsoleteCodeStyleScheme.xml")
    // New default when empty is the official code style
    @Test
    fun `test empty code style scheme`(): Unit = testRead(KotlinStyleGuideCodeStyle.INSTANCE, "emptyCodeStyleScheme.xml")

    private fun testRead(expected: KotlinPredefinedCodeStyle, fileName: String) {

        doWithTemporarySettings {
            val expectedSettings = CodeStyleSettingsManager.getInstance().cloneSettings(CodeStyle.getSettings(project))
            expected.apply(expectedSettings)
            val expectedCustomSettings = expectedSettings.kotlinCustomSettings
            val expectedCommonSettings = expectedSettings.kotlinCommonSettings

            val projectSettings = CodeStyle.getSettings(project)
            val settingsElement = JDOMUtil.load(getTestFile(fileName).readText())
            projectSettings.readExternal(settingsElement)
            assertEquals(projectSettings.kotlinCustomSettings, expectedCustomSettings)
            assertEquals(projectSettings.kotlinCommonSettings, expectedCommonSettings)
        }
    }

    private suspend fun doTestWithScheme(codeStyle: KotlinPredefinedCodeStyle, fileName: String) {
        doWithTemporarySettings {
            timeoutRunBlocking(timeout = 1.minutes, context = Dispatchers.EDT) { ProjectCodeStyleImporter.apply(project, codeStyle) }
            val optionElement = Element("code_scheme")
            optionElement.setAttribute("name", "Project")
            CodeStyle.getSettings(project).writeExternal(optionElement)
            KotlinTestUtils.assertEqualsToFile(getTestFile(fileName), JDOMUtil.writeElement(optionElement))
        }
    }

    private fun doWithTemporarySettings(action: (CodeStyleSettings) -> Unit) {
        val settingsManager = CodeStyleSettingsManager.getInstance(project)
        val tempSettingsBefore = settingsManager.temporarySettings
        try {
            val tempSettings = settingsManager.createTemporarySettings()
            settingsManager.dropTemporarySettings()
            CodeStyle.setMainProjectSettings(project, tempSettings)
            action(tempSettings)
        } finally {
            if (tempSettingsBefore != null) {
                settingsManager.setTemporarySettings(tempSettingsBefore)
            }

            settingsManager.USE_PER_PROJECT_SETTINGS = false
            settingsManager.mainProjectCodeStyle = null
        }
    }

    private fun compareCodeStyle(transformer: (CodeStyleSettings) -> Unit) {
        val settings = CodeStyle.getSettings(project)
        val copyOfSettings = CodeStyleSettingsManager.getInstance().cloneSettings(settings)

        assertTrue(settings.kotlinCommonSettings == settings.kotlinCommonSettings)
        assertTrue(settings.kotlinCustomSettings == settings.kotlinCustomSettings)
        assertTrue(copyOfSettings.kotlinCommonSettings == copyOfSettings.kotlinCommonSettings)
        assertTrue(copyOfSettings.kotlinCustomSettings == copyOfSettings.kotlinCustomSettings)
        assertTrue(settings.kotlinCommonSettings == copyOfSettings.kotlinCommonSettings)
        assertTrue(copyOfSettings.kotlinCustomSettings == settings.kotlinCustomSettings)

        transformer(copyOfSettings)

        assertFalse(settings.kotlinCommonSettings == copyOfSettings.kotlinCommonSettings)
        assertFalse(settings.kotlinCustomSettings == copyOfSettings.kotlinCustomSettings)

        assertTrue(copyOfSettings.kotlinCommonSettings == copyOfSettings.kotlinCommonSettings)
        assertTrue(copyOfSettings.kotlinCustomSettings == copyOfSettings.kotlinCustomSettings)
    }

    companion object {
        private val projectFixture = projectFixture(openAfterCreation = true)
    }
}

private fun doTestWithJson(codeStyle: KotlinPredefinedCodeStyle, fileName: String) {
    val jsonScheme = getTestFile("$fileName.json")

    val testScheme = createTestScheme()
    val settings = testScheme.codeStyleSettings
    codeStyle.apply(settings)

    val kotlinCustomCodeStyle = settings.kotlinCustomSettings
    kotlinCustomCodeStyle.PACKAGES_TO_USE_STAR_IMPORTS.addEntry(KotlinPackageEntry("java.util", false))
    kotlinCustomCodeStyle.PACKAGES_TO_USE_STAR_IMPORTS.addEntry(KotlinPackageEntry("kotlinx.android.synthetic", true))
    kotlinCustomCodeStyle.PACKAGES_TO_USE_STAR_IMPORTS.addEntry(KotlinPackageEntry("io.ktor", true))

    val exporter = CodeStyleSchemeJsonExporter()
    val outputStream = ByteArrayOutputStream()
    exporter.exportScheme(testScheme, outputStream, listOf("kotlin"))
    KotlinTestUtils.assertEqualsToFile(jsonScheme, outputStream.toString())
}

private fun getTestFile(fileName: String): File = File(IDEA_TEST_DATA_DIR, "codeStyle/$fileName").also { assert(it.exists()) }

private fun createTestScheme() = object : CodeStyleScheme {
    private val mySettings = CodeStyle.createTestSettings()
    override fun getName(): String = "Test"

    override fun isDefault(): Boolean = false

    override fun getCodeStyleSettings(): CodeStyleSettings = mySettings
}