// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeInsight.postfix.test

import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.artifacts.KotlinJvmLightProjectDescriptor
import org.jetbrains.kotlin.idea.refactoring.KotlinCommonRefactoringSettings
import org.jetbrains.kotlin.idea.util.application.executeCommand
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

/**
 * Regression test for [KTIJ-38065](https://youtrack.jetbrains.com/issue/KTIJ-38065): .var postfix completion changes `introduce variable#declare with var` setting
 * must not mutate the persistent `INTRODUCE_DECLARE_WITH_VAR` refactoring setting.
 * The postfix template and the Introduce Variable refactoring's default are conceptually independent.
 */
@TestApplication
class KotlinIntroduceVariablePostfixTemplateSettingsTest {
    companion object {
        private val projectFixture = lightJavaProjectFixture(KotlinJvmLightProjectDescriptor.DEFAULT)
    }

    private val myFixture by lightJavaCodeInsightFixture(projectFixture)

    @BeforeEach
    fun setUpTemplateTesting() {
        TemplateManagerImpl.setTemplateTesting(myFixture.testRootDisposable)
    }

    private val settings get() = KotlinCommonRefactoringSettings.getInstance()

    @Test
    fun testVarPostfixDoesNotChangeIntroduceWithVarSettingWhenFalse() {
        doTest(initialSetting = false, fileText = "fun bar() = 1\nfun foo() { val x = bar().var<caret> }")
    }

    @Test
    fun testVarPostfixDoesNotChangeIntroduceWithVarSettingWhenTrue() {
        doTest(initialSetting = true, fileText = "fun bar() = 1\nfun foo() { val x = bar().var<caret> }")
    }

    @Test
    fun testValPostfixDoesNotChangeIntroduceWithVarSettingWhenTrue() {
        doTest(initialSetting = true, fileText = "fun bar() = 1\nfun foo() { val x = bar().val<caret> }")
    }

    @Test
    fun testValPostfixDoesNotChangeIntroduceWithVarSettingWhenFalse() {
        doTest(initialSetting = false, fileText = "fun bar() = 1\nfun foo() { val x = bar().val<caret> }")
    }

    private fun doTest(initialSetting: Boolean, fileText: String): Unit = timeoutRunBlocking(1.minutes) {
        val originalSetting = settings.INTRODUCE_DECLARE_WITH_VAR
        try {
            settings.INTRODUCE_DECLARE_WITH_VAR = initialSetting

            myFixture.configureByText("a.kt", fileText)
            withContext(Dispatchers.EDT) {
                myFixture.type("\t")
                NonBlockingReadActionImpl.waitForAsyncTaskCompletion()

                try {
                    assertEquals(
                        initialSetting,
                        settings.INTRODUCE_DECLARE_WITH_VAR,
                        "Postfix template expansion must not modify INTRODUCE_DECLARE_WITH_VAR",
                    )
                } finally {
                    val templateState = TemplateManagerImpl.getTemplateState(myFixture.editor)
                    if (templateState?.isFinished == false) {
                        myFixture.project.executeCommand("") { templateState.gotoEnd(false) }
                    }
                }
            }
        } finally {
            settings.INTRODUCE_DECLARE_WITH_VAR = originalSetting
        }
    }
}
