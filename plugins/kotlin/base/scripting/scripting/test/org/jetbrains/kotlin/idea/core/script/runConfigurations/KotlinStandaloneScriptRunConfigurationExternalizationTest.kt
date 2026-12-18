// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script.runConfigurations

import com.intellij.openapi.util.JDOMUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.assertj.core.api.Assertions.assertThat
import org.jdom.Element
import org.jetbrains.kotlin.idea.core.script.script.KotlinStandaloneScriptRunConfiguration
import org.jetbrains.kotlin.idea.core.script.script.KotlinStandaloneScriptRunConfigurationOptions
import org.jetbrains.kotlin.idea.core.script.script.kotlinStandaloneScriptRunConfigurationType
import org.junit.jupiter.api.Test

@TestApplication
internal class KotlinStandaloneScriptRunConfigurationExternalizationTest {
    companion object {
        private val projectFixture = projectFixture()
    }

    @Test
    fun `the script file path survives a save`() {
        val configuration = createConfiguration()
        configuration.filePath = "/home/user/script.kts"

        val element = Element("configuration")
        configuration.writeExternal(element)
        val loaded = createConfiguration()
        loaded.readExternal(element)

        assertThat(loaded.filePath).isEqualTo("/home/user/script.kts")
    }

    @Test
    fun `a file of the former hand-written format loads`() {
        val element = JDOMUtil.load("""
            <configuration name="script.kts" type="KotlinStandaloneScriptRunConfigurationType">
              <option name="filePath" value="/home/user/script.kts" />
            </configuration>
            """.trimIndent())

        val loaded = createConfiguration()
        loaded.readExternal(element)

        assertThat(loaded.filePath).isEqualTo("/home/user/script.kts")
    }

    @Test
    fun `an option without a value of the former format loads as null`() {
        val element = JDOMUtil.load("""
            <configuration name="script.kts" type="KotlinStandaloneScriptRunConfigurationType">
              <option name="filePath" />
            </configuration>
            """.trimIndent())

        val loaded = createConfiguration()
        loaded.readExternal(element)

        assertThat(loaded.filePath).isNull()
    }

    @Test
    fun `a save keeps the option name of the former format`() {
        val configuration = createConfiguration()
        configuration.filePath = "/home/user/script.kts"

        val element = Element("configuration")
        configuration.writeExternal(element)

        val options = element.getChildren("option").associate { it.getAttributeValue("name") to it.getAttributeValue("value") }
        assertThat(options["filePath"]).isEqualTo("/home/user/script.kts")
    }

    @Test
    fun `the file path setter bumps the modification count of the options`() {
        val options = KotlinStandaloneScriptRunConfigurationOptions()
        val count = options.modificationCount

        options.filePath = "/home/user/script.kts"

        assertThat(options.modificationCount).isGreaterThan(count)
    }

    private fun createConfiguration(): KotlinStandaloneScriptRunConfiguration {
        return KotlinStandaloneScriptRunConfiguration(projectFixture.get(), kotlinStandaloneScriptRunConfigurationType(), "script.kts")
    }
}
