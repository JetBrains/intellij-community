// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script.actions

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.scripting.definitions.ScriptDefinition
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.script.experimental.api.ScriptAcceptedLocation
import kotlin.script.experimental.api.ScriptCompilationConfiguration
import kotlin.script.experimental.api.acceptedLocations
import kotlin.script.experimental.api.ide
import kotlin.script.experimental.host.ScriptingHostConfiguration

@TestApplication
class NewKotlinScriptActionTest {
    companion object {
        private val projectFixture = sharedCodeInsightProjectFixture()
    }

    private val myFixture by sharedCodeInsightFixture(projectFixture)

    @Test
    fun testEmptyAcceptedLocationsAcceptsAnyDirectory() {
        assertTrue(isAccepted(emptyList()))
    }

    @Test
    fun testEverywhereAcceptedLocationAcceptsAnyDirectory() {
        assertTrue(isAccepted(listOf(ScriptAcceptedLocation.Everywhere)))
    }

    @Test
    fun testProjectAcceptedLocationAcceptsContentRootDirectory() {
        assertTrue(isAccepted(listOf(ScriptAcceptedLocation.Project)))
    }

    @Test
    fun testLibrariesAcceptedLocationRejectsContentRootDirectory() {
        assertFalse(isAccepted(listOf(ScriptAcceptedLocation.Libraries)))
    }

    private fun isAccepted(acceptedLocations: List<ScriptAcceptedLocation>): Boolean {
        val directory = myFixture.tempDirFixture.findOrCreateDir(".")
        return runReadActionBlocking { isScriptLocationAccepted(testDefinition(acceptedLocations), directory, myFixture.project) }
    }

    private fun testDefinition(acceptedLocations: List<ScriptAcceptedLocation>): ScriptDefinition =
        object : ScriptDefinition.FromConfigurations(
            ScriptingHostConfiguration {},
            ScriptCompilationConfiguration {
                ide.acceptedLocations(acceptedLocations)
            },
            null
        ) {}
}
