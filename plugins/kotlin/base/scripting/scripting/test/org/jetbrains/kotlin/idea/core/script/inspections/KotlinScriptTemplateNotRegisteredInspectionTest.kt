// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script.inspections

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.jetbrains.kotlin.idea.core.script.settings.KotlinScriptingSettings
import org.jetbrains.kotlin.idea.core.script.settings.parsedClassNames
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class KotlinScriptTemplateNotRegisteredInspectionTest {
    companion object {
        private val projectFixture = lightJavaProjectFixture(
            KotlinWithJdkAndRuntimeLightProjectDescriptor(
                listOf(TestKotlinArtifacts.kotlinStdlib, TestKotlinArtifacts.kotlinScriptingCommon),
                emptyList(),
            )
        )
    }

    private val myFixture by lightJavaCodeInsightFixture(projectFixture)

    private val project get() = myFixture.project

    @BeforeEach
    fun setUp() {
        KotlinScriptingSettings.getInstance(project).update {
            KotlinScriptingSettings.State()
        }
        myFixture.enableInspections(KotlinScriptTemplateNotRegisteredInspection())
    }

    @Test
    fun testNoHighlightOnClassWithoutAnnotation(): Unit = onEdt {
        myFixture.configureByText(
            KotlinFileType.INSTANCE, """
                package com.example
                class PlainClass
            """.trimIndent()
        )
        assertThat(myFixture.doHighlighting(HighlightSeverity.WARNING)).isEmpty()
    }

    @Test
    fun testHighlightsBothIssuesAndOffersBothFixes(): Unit = onEdt {
        myFixture.configureByText(
            KotlinFileType.INSTANCE, """
                package com.example
                import kotlin.script.experimental.annotations.KotlinScript
                @KotlinScript
                class <warning descr="Script definition is not registered in settings and has no marker file for JAR auto-discovery.">My<caret>Script</warning>
            """.trimIndent()
        )
        myFixture.checkHighlighting(true, false, false, false)
        val fixNames = inspectionFixNames()
        assertThat(fixNames).contains("Register in Kotlin Scripting settings", "Create marker file")
    }

    @Test
    fun testOnlyMarkerFixOfferedWhenAlreadyRegistered(): Unit = onEdt {
        KotlinScriptingSettings.getInstance(project).update {
            it.copy(explicitTemplateClassNames = "com.example.MyScript")
        }
        myFixture.configureByText(
            KotlinFileType.INSTANCE, """
                package com.example
                import kotlin.script.experimental.annotations.KotlinScript
                @KotlinScript
                class <warning descr="Script definition has no marker file at META-INF/kotlin/script/templates/.">My<caret>Script</warning>
            """.trimIndent()
        )
        myFixture.checkHighlighting(true, false, false, false)
        val fixNames = inspectionFixNames()
        assertThat(fixNames).contains("Create marker file")
        assertThat(fixNames).doesNotContain("Register in Kotlin Scripting settings")
    }

    @Test
    fun testRegisterQuickFixPopulatesSettings(): Unit = onEdt {
        myFixture.configureByText(
            KotlinFileType.INSTANCE, """
                package com.example
                import kotlin.script.experimental.annotations.KotlinScript
                @KotlinScript
                class My<caret>Script
            """.trimIndent()
        )
        val fix = myFixture.findSingleIntention("Register in Kotlin Scripting settings")
        myFixture.launchAction(fix)

        val state = KotlinScriptingSettings.getInstance(project).state
        assertTrue(
            "com.example.MyScript" in state.parsedClassNames,
            "Settings explicit FQN list should contain com.example.MyScript after the fix; actual=${state.parsedClassNames}"
        )
    }

    @Test
    fun testHighlightsObjectAndOffersBothFixes(): Unit = onEdt {
        myFixture.configureByText(
            KotlinFileType.INSTANCE, """
                package com.example
                import kotlin.script.experimental.annotations.KotlinScript
                @KotlinScript
                object <warning descr="Script definition is not registered in settings and has no marker file for JAR auto-discovery.">My<caret>Script</warning>
            """.trimIndent()
        )
        myFixture.checkHighlighting(true, false, false, false)
        val fixNames = inspectionFixNames()
        assertThat(fixNames).contains("Register in Kotlin Scripting settings", "Create marker file")
    }

    @Test
    fun testNoHighlightOnObjectWithoutAnnotation(): Unit = onEdt {
        myFixture.configureByText(
            KotlinFileType.INSTANCE, """
                package com.example
                object PlainObject
            """.trimIndent()
        )
        assertThat(myFixture.doHighlighting(HighlightSeverity.WARNING)).isEmpty()
    }

    private fun inspectionFixNames(): List<String> =
        myFixture.availableIntentions.map(IntentionAction::getText)

    private fun onEdt(action: () -> Unit) {
        timeoutRunBlocking(1.minutes) { withContext(Dispatchers.EDT) { action() } }
    }
}
