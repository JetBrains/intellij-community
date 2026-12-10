// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.core.script.inspections

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.registerExtension
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.idea.core.script.definitions.ScriptDefinitionProviderImpl
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.script.experimental.api.KotlinType
import kotlin.script.experimental.api.fileExtension
import kotlin.script.experimental.host.ScriptDefinition
import kotlin.script.experimental.host.ScriptingHostConfiguration
import kotlin.script.experimental.host.createScriptDefinitionFromTemplate
import kotlin.script.experimental.intellij.ScriptDefinitionsProvider
import kotlin.script.experimental.jvm.defaultJvmScriptingHostConfiguration
import kotlin.script.experimental.templates.ScriptWithArgs

/**
 * Checks [MainKtsAnnotationUsageInPlainKtsInspection.isApplicableByPsi] directly.
 * A light test cannot highlight a script, because the script has no workspace model entity.
 */
@TestApplication
class MainKtsAnnotationUsageInPlainKtsInspectionTest {
    companion object {
        private val projectFixture = kotlinProjectFixture()
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)
    private val project get() = myFixture.project

    @TestDisposable
    lateinit var testRootDisposable: Disposable

    private val inspection = MainKtsAnnotationUsageInPlainKtsInspection()

    @Test
    fun testDependsOnInBundledDefinitionScript() = assertTrue(isApplicable("test.kts", "DependsOn"))

    @Test
    fun testRepositoryInBundledDefinitionScript() = assertTrue(isApplicable("test.kts", "Repository"))

    @Test
    fun testImportInBundledDefinitionScript() = assertTrue(isApplicable("test.kts", "Import"))

    @Test
    fun testCustomDefinitionScript() {
        registerCustomDefinition()
        assertFalse(isApplicable("test.custom.kts", "DependsOn"))
    }

    @Test
    fun testNonScriptFile() = assertFalse(isApplicable("test.kt", "DependsOn"))

    private fun isApplicable(fileName: String, annotationName: String): Boolean {
        myFixture.configureByText(fileName, "@file:$annotationName(\"org.example:demo:1.0\")\n")
        return runReadActionBlocking {
            val annotationEntry = PsiTreeUtil.findChildOfType(myFixture.file, KtAnnotationEntry::class.java)!!
            inspection.isApplicableByPsi(annotationEntry)
        }
    }

    private fun registerCustomDefinition() {
        val customDefinition = createScriptDefinitionFromTemplate(
            KotlinType(ScriptWithArgs::class),
            defaultJvmScriptingHostConfiguration,
            compilation = { fileExtension("custom.kts") }
        )

        project.registerExtension(
            ScriptDefinitionsProvider.EP_NAME,
            object : ScriptDefinitionsProvider {
                override val id: String = "MainKtsAnnotationUsageInPlainKtsInspectionTest"
                override fun provideDefinitions(
                    baseHostConfiguration: ScriptingHostConfiguration,
                    loadedScriptDefinitions: List<ScriptDefinition>,
                ): Iterable<ScriptDefinition> = listOf(customDefinition)
            },
            testRootDisposable,
        )

        runBlocking { ScriptDefinitionProviderImpl.getInstance(project).awaitLoading() }
    }
}
