// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduce

import com.intellij.application.options.CodeStyle
import com.intellij.openapi.application.runReadAction
import com.intellij.psi.codeStyle.CodeStyleSettingsManager
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import org.editorconfig.Utils
import org.editorconfig.configmanagement.EditorConfigActionUtil
import org.editorconfig.configmanagement.extended.EditorConfigCodeStyleSettingsModifier
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.KotlinFirExtractFunctionHandler
import org.jetbrains.kotlin.idea.refactoring.introduce.doInplaceIntroduceFunctionTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals

abstract class AbstractK2InplaceIntroduceFunctionTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs [doInplaceIntroduceFunctionTest] with [KotlinFirExtractFunctionHandler] for [testDataFilePath]
     * relative to the `@TestRoot` of the generated class. The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest(
            {
                doInplaceIntroduceFunctionTest(fixture, it, { test -> runWithEditorConfig(fixture, test) }) { allContainersEnabled ->
                    KotlinFirExtractFunctionHandler(allContainersEnabled)
                }
            },
            javaClass,
            testDataFilePath,
        )
    }

    @AfterEach
    fun invalidateProjectCaches() {
        fixture.project.invalidateCaches()
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

/**
 * Runs [test] with an `.editorconfig` file that sets the indent size to 2, and checks that the main file gets it.
 * After the test, it resets the EditorConfig settings and the temporary code style settings of the project.
 */
private fun runWithEditorConfig(fixture: JavaCodeInsightTestFixture, test: () -> Unit) {
    val project = fixture.project
    val temporarySettings = CodeStyleSettingsManager.getInstance(project).temporarySettings
    CodeStyle.dropTemporarySettings(project)
    val editorConfigEnabled = Utils.isEnabled(project)
    try {
        EditorConfigCodeStyleSettingsModifier.Handler.setEnabledInTests(true)
        Utils.isEnabledInTests = true
        Utils.setFullIntellijSettingsSupportEnabledInTest(true)
        EditorConfigActionUtil.setEditorConfigEnabled(project, true)
        fixture.addFileToProject(
            ".editorconfig", """
            root = true

            [*.kt]
            ij_kotlin_code_style_defaults = KOTLIN_OFFICIAL
            indent_style = space
            indent_size = 2
            ij_continuation_indent_size = 2
            max_line_length = 80
            ij_kotlin_allow_trailing_comma = true
            ij_kotlin_continuation_indent_in_parameter_lists = true
            ij_kotlin_else_on_new_line = true
        """.trimIndent()
        )
        Utils.fireEditorConfigChanged(project)
        test()
        assertEquals(2, runReadAction { CodeStyle.getIndentOptions(fixture.file).INDENT_SIZE })
    } finally {
        EditorConfigActionUtil.setEditorConfigEnabled(project, editorConfigEnabled)
        Utils.isEnabledInTests = false
        Utils.setFullIntellijSettingsSupportEnabledInTest(false)
        EditorConfigCodeStyleSettingsModifier.Handler.setEnabledInTests(false)
        Utils.fireEditorConfigChanged(project)
        if (temporarySettings != null) {
            CodeStyle.setTemporarySettings(project, temporarySettings)
        }
    }
}
