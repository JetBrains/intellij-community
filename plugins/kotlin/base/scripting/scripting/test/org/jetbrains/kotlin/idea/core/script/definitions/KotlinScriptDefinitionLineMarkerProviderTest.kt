// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script.definitions

import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.jetbrains.kotlin.idea.core.script.KotlinBaseScriptingBundle
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class KotlinScriptDefinitionLineMarkerProviderTest {
    companion object {
        private val projectFixture = lightJavaProjectFixture(
            KotlinWithJdkAndRuntimeLightProjectDescriptor(
                listOf(TestKotlinArtifacts.kotlinStdlib, TestKotlinArtifacts.kotlinScriptingCommon),
                emptyList(),
            )
        )
    }

    private val myFixture by lightJavaCodeInsightFixture(projectFixture)

    @Test
    fun testGutterOnClass(): Unit = onEdt {
        assertEquals(1, scriptDefinitionGutterCount("class MyScript"))
    }

    @Test
    fun testGutterOnObject(): Unit = onEdt {
        assertEquals(1, scriptDefinitionGutterCount("object MyScript"))
    }

    @Test
    fun testNoGutterOnObjectWithoutAnnotation(): Unit = onEdt {
        myFixture.configureByText(KotlinFileType.INSTANCE, "package com.example\nobject PlainObject")
        assertEquals(0, countScriptDefinitionGutters())
    }

    private fun scriptDefinitionGutterCount(declaration: String): Int {
        myFixture.configureByText(
            KotlinFileType.INSTANCE, """
                package com.example
                import kotlin.script.experimental.annotations.KotlinScript
                @KotlinScript
                $declaration
            """.trimIndent()
        )
        return countScriptDefinitionGutters()
    }

    private fun countScriptDefinitionGutters(): Int {
        val missingMarker = KotlinBaseScriptingBundle.message("gutter.script.definition.setup.marker.missing")
        return myFixture.findAllGutters().count { it.tooltipText?.contains(missingMarker) == true }
    }

    private fun onEdt(action: () -> Unit) {
        timeoutRunBlocking(1.minutes) { withContext(Dispatchers.EDT) { action() } }
    }
}
